#ifndef VORTEK_PIPELINE_DISK_CACHE_H
#define VORTEK_PIPELINE_DISK_CACHE_H

#include "vortek.h"

/**
 * A VkPipelineCache kept on disk. DXVK 2.x creates its pipelines without a cache and, on GPUs
 * without graphics pipeline libraries (Mali), compiles every pipeline at run time: without a
 * persistent driver cache each launch recompiles every shader of the game (minutes of CPU
 * time while loading). Pipelines created without a cache use this one, saved periodically.
 */
typedef struct PipelineDiskCache {
    VkDevice device;
    VkPipelineCache cache;
    pthread_mutex_t mutex;
    uint32_t newPipelines;
    uint64_t lastSaveTime;
    bool saving;
    char path[256];
} PipelineDiskCache;

extern PipelineDiskCache* PipelineDiskCache_create(VkPhysicalDevice physicalDevice, VkDevice device);
extern void PipelineDiskCache_onPipelinesCreated(PipelineDiskCache* diskCache, uint32_t count);
extern void PipelineDiskCache_destroy(PipelineDiskCache* diskCache);

#endif
