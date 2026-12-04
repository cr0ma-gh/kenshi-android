#include <time.h>
#include <sys/stat.h>
#include <unistd.h>

#include "pipeline_disk_cache.h"
#include "vulkan_helper.h"
#include "file_utils.h"

#define PIPELINE_CACHE_DIR APP_CACHE_DIR "/vortek_pipelines"
#define SAVE_MIN_NEW_PIPELINES 32
#define SAVE_MIN_INTERVAL_SECONDS 20
#define SAVE_IDLE_INTERVAL_SECONDS 60
#define MAX_CACHE_FILE_SIZE (512 * 1024 * 1024)

typedef struct PipelineCacheHeader {
    uint32_t headerSize;
    uint32_t headerVersion;
    uint32_t vendorID;
    uint32_t deviceID;
    uint8_t pipelineCacheUUID[VK_UUID_SIZE];
} PipelineCacheHeader;

static uint64_t currentTimeSeconds() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec;
}

static void saveCache(PipelineDiskCache* diskCache) {
    size_t size = 0;
    if (vulkanWrapper.vkGetPipelineCacheData(diskCache->device, diskCache->cache, &size, NULL) != VK_SUCCESS || size == 0 || size > MAX_CACHE_FILE_SIZE) return;

    void* data = malloc(size);
    if (!data) return;
    VkResult result = vulkanWrapper.vkGetPipelineCacheData(diskCache->device, diskCache->cache, &size, data);
    if (result == VK_SUCCESS || result == VK_INCOMPLETE) {
        char tmpPath[sizeof(diskCache->path) + 8];
        snprintf(tmpPath, sizeof(tmpPath), "%s.tmp", diskCache->path);
        if (filePutContents(tmpPath, data, size)) rename(tmpPath, diskCache->path);
        else remove(tmpPath);
    }
    free(data);
}

PipelineDiskCache* PipelineDiskCache_create(VkPhysicalDevice physicalDevice, VkDevice device) {
    VkPhysicalDeviceProperties properties = {0};
    vulkanWrapper.vkGetPhysicalDeviceProperties(physicalDevice, &properties);

    PipelineDiskCache* diskCache = calloc(1, sizeof(PipelineDiskCache));
    diskCache->device = device;
    pthread_mutex_init(&diskCache->mutex, NULL);
    diskCache->lastSaveTime = currentTimeSeconds();

    createDirectory(PIPELINE_CACHE_DIR);
    snprintf(diskCache->path, sizeof(diskCache->path), PIPELINE_CACHE_DIR "/%04x-%04x-%08x.bin", properties.vendorID, properties.deviceID, properties.driverVersion);

    // load the saved data only if its header matches this exact device and driver build
    size_t size = 0;
    void* initialData = fileGetContents(diskCache->path, NULL, &size);
    if (initialData) {
        PipelineCacheHeader* header = initialData;
        bool valid = size >= sizeof(PipelineCacheHeader) &&
                     header->headerSize >= sizeof(PipelineCacheHeader) &&
                     header->headerVersion == VK_PIPELINE_CACHE_HEADER_VERSION_ONE &&
                     header->vendorID == properties.vendorID &&
                     header->deviceID == properties.deviceID &&
                     memcmp(header->pipelineCacheUUID, properties.pipelineCacheUUID, VK_UUID_SIZE) == 0;
        if (!valid) {
            free(initialData);
            initialData = NULL;
            size = 0;
        }
    }

    VkPipelineCacheCreateInfo createInfo = {0};
    createInfo.sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO;
    createInfo.initialDataSize = initialData ? size : 0;
    createInfo.pInitialData = initialData;

    VkResult result = vulkanWrapper.vkCreatePipelineCache(device, &createInfo, NULL, &diskCache->cache);
    if (result != VK_SUCCESS && initialData) {
        // rejected data: start from an empty cache
        createInfo.initialDataSize = 0;
        createInfo.pInitialData = NULL;
        result = vulkanWrapper.vkCreatePipelineCache(device, &createInfo, NULL, &diskCache->cache);
    }
    if (initialData) free(initialData);

    if (result != VK_SUCCESS) {
        pthread_mutex_destroy(&diskCache->mutex);
        free(diskCache);
        return NULL;
    }
    return diskCache;
}

void PipelineDiskCache_onPipelinesCreated(PipelineDiskCache* diskCache, uint32_t count) {
    bool save = false;
    pthread_mutex_lock(&diskCache->mutex);
    diskCache->newPipelines += count;
    uint64_t now = currentTimeSeconds();
    uint64_t elapsed = now - diskCache->lastSaveTime;
    if (!diskCache->saving && diskCache->newPipelines > 0 &&
        ((diskCache->newPipelines >= SAVE_MIN_NEW_PIPELINES && elapsed >= SAVE_MIN_INTERVAL_SECONDS) || elapsed >= SAVE_IDLE_INTERVAL_SECONDS)) {
        diskCache->saving = true;
        diskCache->newPipelines = 0;
        save = true;
    }
    pthread_mutex_unlock(&diskCache->mutex);

    if (save) {
        saveCache(diskCache);
        pthread_mutex_lock(&diskCache->mutex);
        diskCache->lastSaveTime = currentTimeSeconds();
        diskCache->saving = false;
        pthread_mutex_unlock(&diskCache->mutex);
    }
}

void PipelineDiskCache_destroy(PipelineDiskCache* diskCache) {
    if (!diskCache) return;
    pthread_mutex_lock(&diskCache->mutex);
    bool dirty = diskCache->newPipelines > 0;
    pthread_mutex_unlock(&diskCache->mutex);
    if (dirty) saveCache(diskCache);

    vulkanWrapper.vkDestroyPipelineCache(diskCache->device, diskCache->cache, NULL);
    pthread_mutex_destroy(&diskCache->mutex);
    free(diskCache);
}
