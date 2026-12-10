// SPDX-FileCopyrightText: Copyright 2020 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <deque>
#include <utility>
#include <vector>

#include "common/common_types.h"

namespace Vulkan {

class MasterSemaphore;

/**
 * Handles a pool of resources protected by fences. Manages resource overflow allocating more
 * resources.
 */
class ResourcePool {
public:
    explicit ResourcePool() = default;
    explicit ResourcePool(MasterSemaphore& master_semaphore, size_t grow_step);

    virtual ~ResourcePool() = default;

    ResourcePool& operator=(ResourcePool&&) noexcept = default;
    ResourcePool(ResourcePool&&) noexcept = default;

    ResourcePool& operator=(const ResourcePool&) = default;
    ResourcePool(const ResourcePool&) = default;

protected:
    size_t CommitResource();

    /// Tick guarding the given resource: it becomes recyclable once the GPU passes it.
    [[nodiscard]] u64 ResourceTick(size_t index) const noexcept { return ticks[index]; }

    /// Push the guard tick of an already-committed resource forward to the current submission.
    /// Used when a resource is re-bound by a later draw (descriptor-set reuse cache): without the
    /// refresh a subsequent CommitResource could recycle it while the newer draw is in flight.
    void RefreshTick(size_t index) noexcept;

    /// Called when a chunk of resources have to be allocated.
    virtual void Allocate(size_t begin, size_t end) = 0;

private:
    /// Manages pool overflow allocating new resources.
    size_t ManageOverflow();

    /// Allocates a new page of resources.
    void Grow();

    MasterSemaphore* master_semaphore{};
    size_t grow_step = 0;   ///< Number of new resources created after an overflow
    std::vector<u64> ticks; ///< Ticks for each resource
    /// First never-committed entry of the current page. Grown pages are consumed fully
    /// (grow_step entries) before allocating another page; without this cursor only the
    /// first entry of each page was ever handed out and the rest were stranded.
    size_t next_fresh = 0;
    /// FIFO of in-flight resources in commit order. Commits stamp the non-decreasing
    /// CurrentTick, so the front always carries the oldest guard tick and CommitResource pops
    /// it in O(1). ticks[] is the authority: RefreshTick re-arms an entry's guard without
    /// touching the queue, in which case CommitResource scans past the re-armed front (rare).
    /// Every allocated resource is in the queue exactly once: freshly grown pages enter it on
    /// their first commit and reused entries are re-stamped and pushed back.
    std::deque<std::pair<u64, size_t>> wait_queue;
};

} // namespace Vulkan
