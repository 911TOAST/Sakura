// SPDX-FileCopyrightText: Copyright 2020 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include <optional>

#include "video_core/renderer_vulkan/vk_master_semaphore.h"
#include "video_core/renderer_vulkan/vk_resource_pool.h"

namespace Vulkan {

ResourcePool::ResourcePool(MasterSemaphore& master_semaphore_, size_t grow_step_)
    : master_semaphore{&master_semaphore_}, grow_step{grow_step_} {}

void ResourcePool::RefreshTick(size_t index) noexcept {
    ticks[index] = master_semaphore->CurrentTick();
}

size_t ResourcePool::CommitResource() {
    // Completed ticks never go backwards. wait_queue holds every allocated resource in commit
    // order; commits stamp the non-decreasing CurrentTick, so the front always carries the
    // oldest guard tick and a single comparison usually replaces the old O(n) ticks[] scan.
    // ticks[] stays the authority: RefreshTick may re-arm an entry for the descriptor-set
    // reuse cache without touching the queue, so a front whose stored tick has passed but
    // whose ticks[] guard has not is re-armed and the queue is scanned for the next free one.
    const auto try_acquire = [&]() -> std::optional<size_t> {
        if (wait_queue.empty() || master_semaphore->KnownGpuTick() < wait_queue.front().first) {
            // Front (oldest guard) still in flight: every queued resource is too.
            return std::nullopt;
        }
        if (master_semaphore->KnownGpuTick() >= ticks[wait_queue.front().second]) {
            const size_t index = wait_queue.front().second;
            wait_queue.pop_front();
            // Re-stamp for the new submission and push to the back; CurrentTick >= the popped
            // tick, so the queue stays tick-ordered.
            ticks[index] = master_semaphore->CurrentTick();
            wait_queue.emplace_back(ticks[index], index);
            return index;
        }
        // Front was re-armed by RefreshTick (rare: only after a descriptor-set cache hit);
        // scan the rest for a genuinely free entry.
        for (auto it = std::next(wait_queue.begin()); it != wait_queue.end(); ++it) {
            if (master_semaphore->KnownGpuTick() >= ticks[it->second]) {
                const size_t index = it->second;
                wait_queue.erase(it);
                ticks[index] = master_semaphore->CurrentTick();
                wait_queue.emplace_back(ticks[index], index);
                return index;
            }
        }
        return std::nullopt;
    };
    if (const auto found = try_acquire()) {
        return *found;
    }
    if (!wait_queue.empty()) {
        // Under pressure only: refresh the fence once, then retry before allocating another
        // pool page.
        master_semaphore->Refresh();
        if (const auto found = try_acquire()) {
            return *found;
        }
    }
    if (next_fresh < ticks.size()) {
        // Grown-but-unused entries from the last page: consume them before allocating more.
        const size_t index = next_fresh++;
        ticks[index] = master_semaphore->CurrentTick();
        wait_queue.emplace_back(ticks[index], index);
        return index;
    }
    const size_t free_resource = ManageOverflow();
    ticks[free_resource] = master_semaphore->CurrentTick();
    wait_queue.emplace_back(ticks[free_resource], free_resource);
    return free_resource;
}

size_t ResourcePool::ManageOverflow() {
    const size_t old_capacity = ticks.size();
    Grow();

    // The first entry of the fresh page is guaranteed free; the rest stays reachable via
    // next_fresh until the page is consumed.
    next_fresh = old_capacity + 1;
    return old_capacity;
}

void ResourcePool::Grow() {
    const size_t old_capacity = ticks.size();
    ticks.resize(old_capacity + grow_step);
    Allocate(old_capacity, old_capacity + grow_step);
}

} // namespace Vulkan
