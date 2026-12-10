#!/usr/bin/env python3
"""Regression check for the draw-burst FlushDrawBurst/DispatchWork recursion bug.

Bug: Scheduler::FlushDrawBurst (multi-draw path) left the pending draws in
draw_burst while recording them into the current command chunk. When a burst
did not fit in the remaining chunk space it called DispatchWork(), which
re-enters FlushDrawBurst(). The re-entrant call restarted from draw 0 against
the still-full chunk, recursed DispatchWork -> FlushDrawBurst without bound,
and overflowed the stack (native crash). renderer_draw_burst defaults on.

Fix invariant (checked against the real source): the packet must be detached
from draw_burst (swap/move into a local) before the recording loop that can
call DispatchWork(), so a re-entrant FlushDrawBurst sees an empty packet.

Part 2 compiles and runs a control-flow model of the fixed algorithm and
asserts termination, exactly-once recording, and draw order for bursts that
(a) exceed the remaining chunk space, (b) arrive when the chunk is nearly
full, (c) fit, and (d) exceed a whole chunk.
"""
import pathlib
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
SCHED = ROOT / "src/video_core/renderer_vulkan/vk_scheduler.cpp"

MODEL = r"""
#include <algorithm>
#include <cstdio>
#include <vector>
struct Chunk {
    static constexpr size_t CAP = 0x40000, PARAM = 24, HDR = 16;
    size_t used = 0;
    std::vector<int> recorded;
    size_t RecordBurst(const int* d, size_t n) {
        if (used + HDR + PARAM > CAP) return 0;
        size_t k = std::min(n, (CAP - used - HDR) / PARAM);
        for (size_t i = 0; i < k; ++i) recorded.push_back(d[i]);
        used += HDR + k * PARAM;
        return k;
    }
    bool Empty() const { return used == 0; }
};
struct Sched {
    Chunk* chunk = new Chunk();
    std::vector<Chunk*> done;
    std::vector<int> draw_burst;
    int depth = 0, max_depth = 0;
    void AcquireNewChunk() { chunk = new Chunk(); }
    void DispatchWork() {
        FlushDrawBurst();
        if (chunk && !chunk->Empty()) { done.push_back(chunk); AcquireNewChunk(); }
    }
    void FlushDrawBurst() {  // fixed: detach packet before the loop
        if (draw_burst.empty()) return;
        max_depth = std::max(max_depth, ++depth);
        std::vector<int> bursts; bursts.swap(draw_burst);
        size_t off = 0;
        while (off < bursts.size()) {
            size_t r = chunk->RecordBurst(bursts.data() + off, bursts.size() - off);
            if (r) off += r;
            if (off < bursts.size()) DispatchWork();
        }
        --depth;
    }
    std::vector<int> all() {
        std::vector<int> o;
        for (auto* c : done) o.insert(o.end(), c->recorded.begin(), c->recorded.end());
        o.insert(o.end(), chunk->recorded.begin(), chunk->recorded.end());
        return o;
    }
};
int run(size_t prefill, int n) {
    Sched s; s.chunk->used = prefill;
    for (int i = 0; i < n; ++i) s.draw_burst.push_back(i);
    s.FlushDrawBurst();
    auto g = s.all();
    bool ok = (int)g.size() == n && s.max_depth <= 2;
    for (size_t i = 0; i < g.size(); ++i) ok = ok && g[i] == (int)i;
    std::printf("prefill=%zu n=%d recorded=%zu max_depth=%d %s\n",
                prefill, n, g.size(), s.max_depth, ok ? "OK" : "FAIL");
    return ok ? 0 : 1;
}
int main() {
    int f = 0;
    f += run(100 * 1024, 8192);
    f += run(0x40000 - 32, 2);
    f += run(0, 100);
    f += run(0, 20000);
    return f;
}
"""


def check_source() -> bool:
    src = SCHED.read_text(encoding="utf-8")
    start = src.index("void Scheduler::FlushDrawBurst()")
    end = src.index("u64 Scheduler::Flush(", start)
    body = src[start:end]

    detach = min(
        (i for i in (body.find("swap(draw_burst)"), body.find("std::move(draw_burst)")) if i >= 0),
        default=-1,
    )
    loop = body.find("while (offset < total)")
    dispatch = body.find("DispatchWork();", body.find("if (total == 1)"))
    multi_dispatch = body.rfind("DispatchWork();")

    ok = True
    if detach < 0:
        print("FAIL: FlushDrawBurst never detaches draw_burst into a local")
        ok = False
    elif not (detach < loop < multi_dispatch):
        print("FAIL: detach must precede the recording loop that calls DispatchWork()")
        ok = False
    # Pre-fix signature: packet cleared only after the loop.
    tail = body[loop:] if loop >= 0 else ""
    if "draw_burst.clear();" in tail and "bursts" not in body[:loop]:
        print("FAIL: draw_burst is only cleared after the recording loop (pre-fix pattern)")
        ok = False
    if dispatch < 0:
        print("FAIL: could not locate DispatchWork() call sites in FlushDrawBurst")
        ok = False
    print("source invariant:", "OK" if ok else "FAIL")
    return ok


def check_model() -> bool:
    cxx = shutil.which("c++") or shutil.which("g++") or shutil.which("clang++")
    if not cxx:
        print("model: SKIPPED (no C++ compiler found)")
        return True
    with tempfile.TemporaryDirectory() as td:
        td = pathlib.Path(td)
        (td / "model.cpp").write_text(MODEL, encoding="utf-8")
        exe = td / "model"
        r = subprocess.run([cxx, "-std=c++20", "-O1", "-o", str(exe), str(td / "model.cpp")],
                           capture_output=True, text=True)
        if r.returncode != 0:
            print("model: COMPILE FAIL\n", r.stderr)
            return False
        r = subprocess.run([str(exe)], capture_output=True, text=True, timeout=60)
        print(r.stdout, end="")
        print("model:", "OK" if r.returncode == 0 else "FAIL")
        return r.returncode == 0


def main() -> int:
    ok = check_source() & check_model()
    print("check_draw_burst:", "PASS" if ok else "FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
