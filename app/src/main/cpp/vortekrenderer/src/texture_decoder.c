#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "texture_decoder.h"
#include "vulkan_helper.h"
#include "bc_decoder.h"
#include "string_utils.h"
#include "file_utils.h"

#define CACHE_DIR APP_CACHE_DIR "/vortek"
#define CACHE_MIN_IMAGE_WIDTH 1024

#define VK_FORMAT_BC_FLAG(f) (1 << (f - VK_FORMAT_BC1_RGB_UNORM_BLOCK))

static bool isCanDecompressFormat(VkFormat format) {
    switch (format) {
        case VK_FORMAT_BC1_RGB_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGB_SRGB_BLOCK:
        case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
        case VK_FORMAT_BC2_UNORM_BLOCK:
        case VK_FORMAT_BC2_SRGB_BLOCK:
        case VK_FORMAT_BC3_UNORM_BLOCK:
        case VK_FORMAT_BC3_SRGB_BLOCK:
        case VK_FORMAT_BC4_UNORM_BLOCK:
        case VK_FORMAT_BC4_SNORM_BLOCK:
        case VK_FORMAT_BC5_UNORM_BLOCK:
        case VK_FORMAT_BC5_SNORM_BLOCK:
            return true;
        default:
            return false;
    }
}

static void getBCInfo(VkFormat format, int* bcN, int* blockSize, bool* isNoAlphaU) {
    *isNoAlphaU = false;
    switch (format) {
        case VK_FORMAT_BC1_RGB_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGB_SRGB_BLOCK:
            *isNoAlphaU = true;
        case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
            *blockSize = 8;
            *bcN = 1;
            break;
        case VK_FORMAT_BC2_UNORM_BLOCK:
        case VK_FORMAT_BC2_SRGB_BLOCK:
            *blockSize = 16;
            *bcN = 2;
            break;
        case VK_FORMAT_BC3_UNORM_BLOCK:
        case VK_FORMAT_BC3_SRGB_BLOCK:
            *blockSize = 16;
            *bcN = 3;
            break;
        case VK_FORMAT_BC4_UNORM_BLOCK:
            *isNoAlphaU = true;
        case VK_FORMAT_BC4_SNORM_BLOCK:
            *blockSize = 8;
            *bcN = 4;
            break;
        case VK_FORMAT_BC5_UNORM_BLOCK:
            *isNoAlphaU = true;
        case VK_FORMAT_BC5_SNORM_BLOCK:
            *blockSize = 16;
            *bcN = 5;
            break;
        default:
            *blockSize = 0;
            *bcN = 0;
            break;
    }
}

// ---- compact decoded formats ----
// BC1 is 4 bits per pixel and BC4/BC5 hold one/two channels: decoding them all to 32-bit BGRA
// wastes 2-4x the memory (on a phone, RAM). They are decoded to 16-bit A1R5G5B5 (BC1: 5:6:5
// endpoints, 1-bit alpha), R8 and R8G8 instead, when the device can sample those formats.
#define COMPACT_A1R5G5B5 (1 << 0)
#define COMPACT_R8_UNORM (1 << 1)
#define COMPACT_R8_SNORM (1 << 2)
#define COMPACT_R8G8_UNORM (1 << 3)
#define COMPACT_R8G8_SNORM (1 << 4)

static uint32_t getCompactFormats(VkPhysicalDevice physicalDevice) {
    static const VkFormat formats[] = {VK_FORMAT_A1R5G5B5_UNORM_PACK16, VK_FORMAT_R8_UNORM, VK_FORMAT_R8_SNORM, VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8_SNORM};
    const VkFormatFeatureFlags required = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
    uint32_t result = 0;
    for (int i = 0; i < 5; i++) {
        VkFormatProperties properties = {0};
        vulkanWrapper.vkGetPhysicalDeviceFormatProperties(physicalDevice, formats[i], &properties);
        if ((properties.optimalTilingFeatures & required) == required) result |= (1 << i);
    }
    return result;
}

VkFormat TextureDecoder_getDecodedFormat(TextureDecoder* textureDecoder, VkFormat format) {
    uint32_t compact = textureDecoder ? textureDecoder->compactFormats : 0;
    switch (format) {
        // UNORM and SRGB views of one image must share a format size: both get A1R5G5B5
        // (the decoded BGRA path has no sRGB either)
        case VK_FORMAT_BC1_RGB_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGB_SRGB_BLOCK:
        case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
            if (compact & COMPACT_A1R5G5B5) return VK_FORMAT_A1R5G5B5_UNORM_PACK16;
            break;
        case VK_FORMAT_BC4_UNORM_BLOCK:
            if ((compact & COMPACT_R8_UNORM) && (compact & COMPACT_R8_SNORM)) return VK_FORMAT_R8_UNORM;
            break;
        case VK_FORMAT_BC4_SNORM_BLOCK:
            if ((compact & COMPACT_R8_UNORM) && (compact & COMPACT_R8_SNORM)) return VK_FORMAT_R8_SNORM;
            break;
        case VK_FORMAT_BC5_UNORM_BLOCK:
            if ((compact & COMPACT_R8G8_UNORM) && (compact & COMPACT_R8G8_SNORM)) return VK_FORMAT_R8G8_UNORM;
            break;
        case VK_FORMAT_BC5_SNORM_BLOCK:
            if ((compact & COMPACT_R8G8_UNORM) && (compact & COMPACT_R8G8_SNORM)) return VK_FORMAT_R8G8_SNORM;
            break;
        default:
            break;
    }
    return DECOMPRESSED_FORMAT;
}

static int getDecodedPixelSize(VkFormat decodedFormat) {
    switch (decodedFormat) {
        case VK_FORMAT_A1R5G5B5_UNORM_PACK16:
        case VK_FORMAT_R8G8_UNORM:
        case VK_FORMAT_R8G8_SNORM:
            return 2;
        case VK_FORMAT_R8_UNORM:
        case VK_FORMAT_R8_SNORM:
            return 1;
        default:
            return 4;
    }
}

/** Packs decoded BGRA8 pixels (in place) into decodedFormat; returns the packed size. */
static size_t packDecodedPixels(uint8_t* data, size_t pixelCount, VkFormat decodedFormat) {
    switch (decodedFormat) {
        case VK_FORMAT_A1R5G5B5_UNORM_PACK16: {
            uint16_t* dst = (uint16_t*)data;
            for (size_t i = 0; i < pixelCount; i++) {
                const uint8_t* p = data + i * 4; // B, G, R, A
                dst[i] = (uint16_t)(((p[3] >= 128) << 15) | ((p[2] >> 3) << 10) | ((p[1] >> 3) << 5) | (p[0] >> 3));
            }
            return pixelCount * 2;
        }
        case VK_FORMAT_R8_UNORM:
        case VK_FORMAT_R8_SNORM:
            // the decoder writes the channel to byte 0 of each pixel
            for (size_t i = 0; i < pixelCount; i++) data[i] = data[i * 4];
            return pixelCount;
        case VK_FORMAT_R8G8_UNORM:
        case VK_FORMAT_R8G8_SNORM:
            for (size_t i = 0; i < pixelCount; i++) {
                uint8_t r = data[i * 4], g = data[i * 4 + 1];
                data[i * 2] = r;
                data[i * 2 + 1] = g;
            }
            return pixelCount * 2;
        default:
            return pixelCount * 4;
    }
}

static void internalDestroyImage(VkDevice device, TextureDecoder_Image* targetImage) {
    if (targetImage->image) vulkanWrapper.vkDestroyImage(device, targetImage->image, NULL);
    MEMFREE(targetImage);
}

static bool readCachedImage(TextureDecoder_Image* image, uint64_t hash, void* result) {
    char filename[128] = {0};
    sprintf(filename, CACHE_DIR "/%lx-%dx%d-%d.imd", hash, image->width, image->height, image->format);

    createDirectory(CACHE_DIR);
    size_t size = image->width * image->height * 4;
    return fileGetContents(filename, result, &size) ? true : false;
}

static void writeImageToCache(TextureDecoder* textureDecoder, TextureDecoder_Image* image, uint64_t hash, void* data) {
    if (textureDecoder->imageCacheSize == 0) return;
    createDirectory(CACHE_DIR);

    char* content = fileGetContents(CACHE_DIR "/.cache-size", NULL, NULL);
    uint64_t currentCacheSize = 0;
    if (content) {
        currentCacheSize = strtoll(content, NULL, 10);
        MEMFREE(content);
    }

    uint64_t maxCacheSize = (uint64_t)textureDecoder->imageCacheSize << 20;
    while (currentCacheSize > maxCacheSize) {
        FindFileInfo fileInfo = {0};
        if (findFirstFile(CACHE_DIR, &fileInfo) && remove(fileInfo.path) == 0) {
            currentCacheSize -= fileInfo.size;
        }
        else return;
    }

    char filename[128] = {0};
    sprintf(filename, CACHE_DIR "/%lx-%dx%d-%d.imd", hash, image->width, image->height, image->format);
    size_t size = image->width * image->height * 4;

    bool success = false;
    if (filePutContents(filename, data, size)) {
        currentCacheSize += size;
        char value[32] = {0};
        sprintf(value, "%ld", currentCacheSize);
        success = filePutContents(CACHE_DIR "/.cache-size", value, strlen(value));
    }

    if (!success) remove(filename);
}

static uint32_t getDeviceSupportedFormats(VkPhysicalDevice physicalDevice) {
    const VkFormat formats[] = {
        VK_FORMAT_BC1_RGB_UNORM_BLOCK,
        VK_FORMAT_BC1_RGB_SRGB_BLOCK,
        VK_FORMAT_BC1_RGBA_UNORM_BLOCK,
        VK_FORMAT_BC1_RGBA_SRGB_BLOCK,
        VK_FORMAT_BC2_UNORM_BLOCK,
        VK_FORMAT_BC2_SRGB_BLOCK,
        VK_FORMAT_BC3_UNORM_BLOCK,
        VK_FORMAT_BC3_SRGB_BLOCK,
        VK_FORMAT_BC4_UNORM_BLOCK,
        VK_FORMAT_BC4_SNORM_BLOCK,
        VK_FORMAT_BC5_UNORM_BLOCK,
        VK_FORMAT_BC5_SNORM_BLOCK
    };

    uint32_t flags = 0;
    for (int i = 0; i < ARRAY_SIZE(formats); i++) {
        VkFormatProperties formatProperties = {0};
        vulkanWrapper.vkGetPhysicalDeviceFormatProperties(physicalDevice, formats[i], &formatProperties);
        if (formatProperties.optimalTilingFeatures > 0) flags |= VK_FORMAT_BC_FLAG(formats[i]);
    }
    return flags;
}

static void destroyDecodeBuffer(TextureDecoder* textureDecoder) {
    if (textureDecoder->decompressedData) {
        vulkanWrapper.vkUnmapMemory(textureDecoder->device, textureDecoder->memory);
        textureDecoder->decompressedData = NULL;
    }
    if (textureDecoder->buffer) {
        vulkanWrapper.vkDestroyBuffer(textureDecoder->device, textureDecoder->buffer, NULL);
        textureDecoder->buffer = NULL;
    }
    if (textureDecoder->memory) {
        vulkanWrapper.vkFreeMemory(textureDecoder->device, textureDecoder->memory, NULL);
        textureDecoder->memory = NULL;
    }
}

// prefers host-visible + coherent + cached memory (fast CPU writes, no flush needed)
static uint32_t findStagingMemoryType(uint32_t typeBits) {
    const VkFlags wanted = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT;
    for (uint32_t i = 0; i < 32; i++) {
        if ((typeBits & (1u << i)) && (getMemoryPropertyFlags(i) & wanted) == wanted) return i;
    }
    for (uint32_t i = 0; i < 32; i++) {
        const VkFlags coherent = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        if ((typeBits & (1u << i)) && (getMemoryPropertyFlags(i) & coherent) == coherent) return i;
    }
    return getMemoryTypeIndex(typeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
}

static void* ensureScratch(void** buffer, size_t* capacity, size_t size) {
    if (*capacity >= size && *buffer) return *buffer;
    free(*buffer);
    size_t newCapacity = size + (size >> 2);
    *buffer = malloc(newCapacity);
    *capacity = *buffer ? newCapacity : 0;
    return *buffer;
}

static bool createDecodeBuffer(TextureDecoder* textureDecoder, uint32_t dataSize) {
    destroyDecodeBuffer(textureDecoder);

    VkBufferCreateInfo bufferInfo = {0};
    bufferInfo.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bufferInfo.size = dataSize;
    bufferInfo.usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT;

    VkBuffer buffer;
    VkResult result = vulkanWrapper.vkCreateBuffer(textureDecoder->device, &bufferInfo, NULL, &buffer);
    if (result != VK_SUCCESS) goto error;
    textureDecoder->buffer = buffer;

    VkMemoryRequirements memReqs = {0};
    vulkanWrapper.vkGetBufferMemoryRequirements(textureDecoder->device, buffer, &memReqs);

    VkMemoryAllocateInfo allocateInfo = {0};
    allocateInfo.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    allocateInfo.allocationSize = textureDecoder->bufferSize = memReqs.size;
    allocateInfo.memoryTypeIndex = findStagingMemoryType(memReqs.memoryTypeBits);

    VkDeviceMemory memory;
    result = vulkanWrapper.vkAllocateMemory(textureDecoder->device, &allocateInfo, NULL, &memory);
    if (result != VK_SUCCESS) goto error;
    textureDecoder->memory = memory;

    result = vulkanWrapper.vkBindBufferMemory(textureDecoder->device, buffer, memory, 0);
    if (result != VK_SUCCESS) goto error;

    result = vulkanWrapper.vkMapMemory(textureDecoder->device, memory, 0, textureDecoder->bufferSize, 0, &textureDecoder->decompressedData);
    if (result != VK_SUCCESS) goto error;
    return true;

error:
    destroyDecodeBuffer(textureDecoder);
    return false;
}

static void destroyCopyCommandBuffer(TextureDecoder* textureDecoder) {
    if (textureDecoder->commandBuffer) {
        vulkanWrapper.vkFreeCommandBuffers(textureDecoder->device, textureDecoder->commandPool, 1, &textureDecoder->commandBuffer);
        textureDecoder->commandBuffer = NULL;
    }
    if (textureDecoder->commandPool) {
        vulkanWrapper.vkDestroyCommandPool(textureDecoder->device, textureDecoder->commandPool, NULL);
        textureDecoder->commandPool = NULL;
    }
    if (textureDecoder->fence) {
        vulkanWrapper.vkDestroyFence(textureDecoder->device, textureDecoder->fence, NULL);
        textureDecoder->fence = NULL;
    }
}

static bool createCopyCommandBuffer(TextureDecoder* textureDecoder, uint32_t graphicsQueueIndex) {
    VkCommandPoolCreateInfo commandPoolInfo = {0};
    commandPoolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    commandPoolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    commandPoolInfo.queueFamilyIndex = graphicsQueueIndex;

    VkResult result = vulkanWrapper.vkCreateCommandPool(textureDecoder->device, &commandPoolInfo, NULL, &textureDecoder->commandPool);
    if (result != VK_SUCCESS) goto error;

    VkCommandBufferAllocateInfo commandBufferInfo = {0};
    commandBufferInfo.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    commandBufferInfo.commandPool = textureDecoder->commandPool;
    commandBufferInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    commandBufferInfo.commandBufferCount = 1;

    result = vulkanWrapper.vkAllocateCommandBuffers(textureDecoder->device, &commandBufferInfo, &textureDecoder->commandBuffer);
    if (result != VK_SUCCESS) goto error;

    VkFenceCreateInfo fenceInfo = {0};
    fenceInfo.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    result = vulkanWrapper.vkCreateFence(textureDecoder->device, &fenceInfo, NULL, &textureDecoder->fence);
    if (result != VK_SUCCESS) goto error;

    vulkanWrapper.vkGetDeviceQueue(textureDecoder->device, graphicsQueueIndex, 0, &textureDecoder->queue);
    return true;

error:
    destroyCopyCommandBuffer(textureDecoder);
    return false;
}

TextureDecoder* TextureDecoder_create(VkContext* context, VkPhysicalDevice physicalDevice, VkDevice device, VkPhysicalDeviceFeatures* supportedFeatures) {
    if (supportedFeatures->textureCompressionBC) return NULL;
    TextureDecoder* textureDecoder = calloc(1, sizeof(TextureDecoder));
    textureDecoder->device = device;
    textureDecoder->imageCacheSize = context->imageCacheSize;
    // own pool: BCDecoder_decode waits for the whole pool to be idle, so it must not share it
    // with pipeline compilation and semaphore waits
    textureDecoder->threadPool = ThreadPool_init(DECODE_THREAD_POOL_NUM_THREADS);

    createCopyCommandBuffer(textureDecoder, context->graphicsQueueIndex);
    textureDecoder->compactFormats = getCompactFormats(physicalDevice);
    if (context->driverID == VK_DRIVER_ID_SAMSUNG_PROPRIETARY) textureDecoder->deviceSupportedFormats = getDeviceSupportedFormats(physicalDevice);
    return textureDecoder;
}

void TextureDecoder_destroy(TextureDecoder* textureDecoder) {
    ThreadPool_destroy(textureDecoder->threadPool);
    textureDecoder->threadPool = NULL;
    destroyDecodeBuffer(textureDecoder);
    destroyCopyCommandBuffer(textureDecoder);
    MEMFREE(textureDecoder->srcScratch);
    MEMFREE(textureDecoder->dstScratch);

    SparseArray64_free(&textureDecoder->images, true);
    SparseArray64_free(&textureDecoder->boundBuffers, true);
    MEMFREE(textureDecoder->bufferImageCopies.elements);
    MEMFREE(textureDecoder);
}

#define DECODE_BATCH_BUFFER_SIZE (32 * 1024 * 1024)

static void beginCopyBatch(TextureDecoder* textureDecoder) {
    VkCommandBufferBeginInfo beginInfo = {0};
    beginInfo.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    beginInfo.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vulkanWrapper.vkBeginCommandBuffer(textureDecoder->commandBuffer, &beginInfo);
}

static void submitCopyBatch(TextureDecoder* textureDecoder) {
    vulkanWrapper.vkEndCommandBuffer(textureDecoder->commandBuffer);

    VkSubmitInfo submitInfo = {0};
    submitInfo.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submitInfo.commandBufferCount = 1;
    submitInfo.pCommandBuffers = &textureDecoder->commandBuffer;

    vulkanWrapper.vkQueueSubmit(textureDecoder->queue, 1, &submitInfo, textureDecoder->fence);
    vulkanWrapper.vkWaitForFences(textureDecoder->device, 1, &textureDecoder->fence, VK_TRUE, UINT64_MAX);
    vulkanWrapper.vkResetFences(textureDecoder->device, 1, &textureDecoder->fence);
}

/**
 * Decodes every pending BCn upload and copies the result to its image. The decoded data of
 * many uploads is packed into one staging buffer and copied with a single submit (instead of
 * one submit + fence wait per mip level, which made texture loading very slow).
 */
void TextureDecoder_decodeAll(TextureDecoder* textureDecoder) {
    if (ArrayDeque_isEmpty(&textureDecoder->bufferImageCopies)) return;

    uint32_t offset = 0;
    int pendingCopies = 0;
    bool recording = false;

    while (!ArrayDeque_isEmpty(&textureDecoder->bufferImageCopies)) {
        TextureDecoder_BufferImageCopy* bufferImageCopy = ArrayDeque_removeFirst(&textureDecoder->bufferImageCopies);
        if (!bufferImageCopy) continue;

        TextureDecoder_BoundBuffer* srcBuffer = bufferImageCopy->srcBuffer;
        TextureDecoder_Image* dstImage = bufferImageCopy->dstImage;
        if (!srcBuffer || !dstImage) goto next;

        VkBufferImageCopy* region = &bufferImageCopy->region;
        uint32_t width = region->imageExtent.width;
        uint32_t height = region->imageExtent.height;
        // room for whole 4x4 blocks, 16-byte aligned
        uint32_t reserve = (((width + 3) & ~3u) * ((height + 3) & ~3u) * 4 + 15) & ~15u;

        if (!textureDecoder->decompressedData || offset + reserve > textureDecoder->bufferSize) {
            if (pendingCopies > 0) {
                submitCopyBatch(textureDecoder);
                recording = false;
                pendingCopies = 0;
            }
            offset = 0;
            if (!textureDecoder->decompressedData || reserve > textureDecoder->bufferSize) {
                uint32_t size = reserve > DECODE_BATCH_BUFFER_SIZE ? reserve : DECODE_BATCH_BUFFER_SIZE;
                if (!createDecodeBuffer(textureDecoder, size) && !createDecodeBuffer(textureDecoder, reserve)) goto next;
            }
        }

        int blockSize;
        int bcN;
        bool isNoAlphaU;
        getBCInfo(dstImage->format, &bcN, &blockSize, &isNoAlphaU);

        // map only the compressed data of this upload, then copy it to cached memory in one go
        size_t compressedSize = (size_t)((width + 3) / 4) * ((height + 3) / 4) * blockSize;
        size_t dataOffset = srcBuffer->memoryOffset + region->bufferOffset;
        size_t pageSize = (size_t)sysconf(_SC_PAGESIZE);
        size_t mapOffset = dataOffset & ~(pageSize - 1);
        size_t mapSize = dataOffset - mapOffset + compressedSize;
        if (dataOffset + compressedSize > srcBuffer->memory->allocationSize) goto next;

        void* bufferData = mmap(NULL, mapSize, PROT_READ, MAP_SHARED, srcBuffer->memory->fd, mapOffset);
        if (bufferData == MAP_FAILED) {
            mapOffset = 0;
            mapSize = srcBuffer->memory->allocationSize;
            bufferData = mmap(NULL, mapSize, PROT_READ, MAP_SHARED, srcBuffer->memory->fd, 0);
            if (bufferData == MAP_FAILED) goto next;
        }

        void* imageData = ensureScratch(&textureDecoder->srcScratch, &textureDecoder->srcScratchSize, compressedSize + 16);
        void* decoded = ensureScratch(&textureDecoder->dstScratch, &textureDecoder->dstScratchSize, reserve);
        if (!imageData || !decoded) {
            munmap(bufferData, mapSize);
            goto next;
        }
        memcpy(imageData, (char*)bufferData + (dataOffset - mapOffset), compressedSize);
        munmap(bufferData, mapSize);

        uint64_t hash = 0;
        bool isCachedImage = false;
        // disk cache of decoded images (skipped, hash included, when the cache is disabled)
        if (textureDecoder->imageCacheSize > 0 && width >= CACHE_MIN_IMAGE_WIDTH && height >= CACHE_MIN_IMAGE_WIDTH) {
            int memorySize = (width / 4) * (height / 4) * blockSize;
            hash = murmurHash64(imageData, memorySize, dstImage->format);
            isCachedImage = readCachedImage(dstImage, hash, decoded);
        }

        if (!isCachedImage) {
            BCDecoder_decode(imageData, decoded, width, height, bcN, isNoAlphaU, textureDecoder->threadPool);
            if (hash > 0) writeImageToCache(textureDecoder, dstImage, hash, decoded);
        }

        size_t decodedSize = packDecodedPixels(decoded, (size_t)width * height, TextureDecoder_getDecodedFormat(textureDecoder, dstImage->format));
        memcpy((char*)textureDecoder->decompressedData + offset, decoded, decodedSize);

        if (!recording) {
            beginCopyBatch(textureDecoder);
            recording = true;
        }
        else {
            // two uploads in the same batch may target the same subresource: keep them ordered
            VkMemoryBarrier barrier = {0};
            barrier.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
            barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            vulkanWrapper.vkCmdPipelineBarrier(textureDecoder->commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 1, &barrier, 0, NULL, 0, NULL);
        }

        region->bufferOffset = offset;
        region->bufferRowLength = 0;
        region->bufferImageHeight = 0;
        vulkanWrapper.vkCmdCopyBufferToImage(textureDecoder->commandBuffer, textureDecoder->buffer, dstImage->image, bufferImageCopy->dstImageLayout, 1, region);
        offset += reserve;
        pendingCopies++;

        next:
        MEMFREE(bufferImageCopy);
    }

    if (recording) {
        if (pendingCopies > 0) submitCopyBatch(textureDecoder);
        else {
            vulkanWrapper.vkEndCommandBuffer(textureDecoder->commandBuffer);
            vulkanWrapper.vkResetCommandBuffer(textureDecoder->commandBuffer, 0);
        }
    }
}

void TextureDecoder_copyBufferToImage(TextureDecoder* textureDecoder, VkCommandBuffer commandBuffer, VkBuffer srcBuffer, VkImage dstImage, VkImageLayout dstImageLayout, uint32_t regionCount, VkBufferImageCopy* regions) {
    TextureDecoder_BoundBuffer* boundBuffer = SparseArray64_get(&textureDecoder->boundBuffers, (int64_t)srcBuffer);
    if (!boundBuffer) return;

    TextureDecoder_Image* targetImage = SparseArray64_get(&textureDecoder->images, (int64_t)dstImage);
    if (!targetImage) return;

    for (int i = 0; i < regionCount; i++) {
        TextureDecoder_BufferImageCopy* bufferImageCopy = calloc(1, sizeof(TextureDecoder_BufferImageCopy));
        bufferImageCopy->srcBuffer = boundBuffer;
        bufferImageCopy->dstImage = targetImage;
        bufferImageCopy->dstImageLayout = dstImageLayout;
        memcpy(&bufferImageCopy->region, &regions[i], sizeof(VkBufferImageCopy));
        ArrayDeque_addLast(&textureDecoder->bufferImageCopies, bufferImageCopy);
    }
}

void TextureDecoder_copyBufferToImage2(TextureDecoder* textureDecoder, VkCommandBuffer commandBuffer, VkBuffer srcBuffer, VkImage dstImage, VkImageLayout dstImageLayout, VkCopyBufferToImageInfo2* copyBufferToImageInfo) {
    TextureDecoder_BoundBuffer* boundBuffer = SparseArray64_get(&textureDecoder->boundBuffers, (int64_t)srcBuffer);
    if (!boundBuffer) return;

    TextureDecoder_Image* targetImage = SparseArray64_get(&textureDecoder->images, (int64_t)dstImage);
    if (!targetImage) return;

    for (int i = 0; i < copyBufferToImageInfo->regionCount; i++) {
        TextureDecoder_BufferImageCopy* bufferImageCopy = calloc(1, sizeof(TextureDecoder_BufferImageCopy));
        bufferImageCopy->srcBuffer = boundBuffer;
        bufferImageCopy->dstImage = targetImage;
        bufferImageCopy->dstImageLayout = dstImageLayout;

        const char* region = ((char*)&copyBufferToImageInfo->pRegions[i]) + offsetof(VkBufferImageCopy2, bufferOffset);
        memcpy(&bufferImageCopy->region, region, sizeof(VkBufferImageCopy));
        ArrayDeque_addLast(&textureDecoder->bufferImageCopies, bufferImageCopy);
    }
}

bool TextureDecoder_containsImage(TextureDecoder* textureDecoder, VkImage image) {
    return SparseArray64_indexOfKey(&textureDecoder->images, (int64_t)image) >= 0;
}

VkResult TextureDecoder_createImage(TextureDecoder* textureDecoder, VkImageCreateInfo* imageInfo, VkImage* pImage) {
    *pImage = VK_NULL_HANDLE;
    VkResult result;
    if (!isCanDecompressFormat(imageInfo->format)) return VK_ERROR_FORMAT_NOT_SUPPORTED;

    TextureDecoder_Image* newImage = calloc(1, sizeof(TextureDecoder_Image));
    newImage->format = imageInfo->format;
    newImage->width = imageInfo->extent.width;
    newImage->height = imageInfo->extent.height;

    VkFormat decodedFormat = TextureDecoder_getDecodedFormat(textureDecoder, imageInfo->format);
    imageInfo->format = decodedFormat;
    imageInfo->flags &= ~VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT;

    VkImageFormatListCreateInfo* formatListInfo = findNextVkStructure(imageInfo->pNext, VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO);
    if (formatListInfo && formatListInfo->pViewFormats) {
        formatListInfo->viewFormatCount = 1;
        VkFormat* viewFormats = (VkFormat*)formatListInfo->pViewFormats;
        viewFormats[0] = decodedFormat;
    }

    VkImage image;
    result = vulkanWrapper.vkCreateImage(textureDecoder->device, imageInfo, NULL, &image);
    if (result != VK_SUCCESS) goto error;;

    newImage->image = image;
    SparseArray64_put(&textureDecoder->images, (int64_t)image, newImage);

    *pImage = image;
    return result;

error:
    internalDestroyImage(textureDecoder->device, newImage);
    return result;
}

void TextureDecoder_destroyImage(TextureDecoder* textureDecoder, VkImage image) {
    TextureDecoder_Image* targetImage = SparseArray64_get(&textureDecoder->images, (int64_t)image);
    if (targetImage) {
        SparseArray64_remove(&textureDecoder->images, (int64_t)image);
        internalDestroyImage(textureDecoder->device, targetImage);
    }
}

void TextureDecoder_addBoundBuffer(TextureDecoder* textureDecoder, ResourceMemory* memory, VkBuffer buffer, VkDeviceSize memoryOffset) {
    if (memory->fd <= 0) return;
    TextureDecoder_removeBoundBuffer(textureDecoder, buffer);

    TextureDecoder_BoundBuffer* boundBuffer = calloc(1, sizeof(TextureDecoder_BoundBuffer));
    boundBuffer->buffer = buffer;
    boundBuffer->memoryOffset = memoryOffset;
    boundBuffer->memory = memory;

    SparseArray64_put(&textureDecoder->boundBuffers, (int64_t)buffer, boundBuffer);
}

void TextureDecoder_removeBoundBuffer(TextureDecoder* textureDecoder, VkBuffer buffer) {
    TextureDecoder_BoundBuffer* boundBuffer = SparseArray64_get(&textureDecoder->boundBuffers, (int64_t)buffer);
    if (boundBuffer) {
        SparseArray64_remove(&textureDecoder->boundBuffers, (int64_t)buffer);
        MEMFREE(boundBuffer);
    }
}

bool TextureDecoder_isFormatSupported(TextureDecoder* textureDecoder, VkFormat format) {
    if (!isCompressedFormat(format)) return false;
    if (textureDecoder->deviceSupportedFormats > 0) {
        bool result = textureDecoder->deviceSupportedFormats & VK_FORMAT_BC_FLAG(format);
        if (result) return false;
    }
    return true;
}

bool isCompressedFormat(VkFormat format) {
    switch(format) {
        case VK_FORMAT_BC1_RGB_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGB_SRGB_BLOCK:
        case VK_FORMAT_BC1_RGBA_UNORM_BLOCK:
        case VK_FORMAT_BC1_RGBA_SRGB_BLOCK:
        case VK_FORMAT_BC2_UNORM_BLOCK:
        case VK_FORMAT_BC2_SRGB_BLOCK:
        case VK_FORMAT_BC3_UNORM_BLOCK:
        case VK_FORMAT_BC3_SRGB_BLOCK:
        case VK_FORMAT_BC4_UNORM_BLOCK:
        case VK_FORMAT_BC4_SNORM_BLOCK:
        case VK_FORMAT_BC5_UNORM_BLOCK:
        case VK_FORMAT_BC5_SNORM_BLOCK:
        case VK_FORMAT_BC6H_UFLOAT_BLOCK:
        case VK_FORMAT_BC6H_SFLOAT_BLOCK:
        case VK_FORMAT_BC7_UNORM_BLOCK:
        case VK_FORMAT_BC7_SRGB_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8_UNORM_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8_SRGB_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8A1_UNORM_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8A1_SRGB_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8A8_UNORM_BLOCK:
        case VK_FORMAT_ETC2_R8G8B8A8_SRGB_BLOCK:
        case VK_FORMAT_EAC_R11_UNORM_BLOCK:
        case VK_FORMAT_EAC_R11_SNORM_BLOCK:
        case VK_FORMAT_EAC_R11G11_UNORM_BLOCK:
        case VK_FORMAT_EAC_R11G11_SNORM_BLOCK:
        case VK_FORMAT_ASTC_4x4_UNORM_BLOCK:
        case VK_FORMAT_ASTC_4x4_SRGB_BLOCK:
        case VK_FORMAT_ASTC_5x4_UNORM_BLOCK:
        case VK_FORMAT_ASTC_5x4_SRGB_BLOCK:
        case VK_FORMAT_ASTC_5x5_UNORM_BLOCK:
        case VK_FORMAT_ASTC_5x5_SRGB_BLOCK:
        case VK_FORMAT_ASTC_6x5_UNORM_BLOCK:
        case VK_FORMAT_ASTC_6x5_SRGB_BLOCK:
        case VK_FORMAT_ASTC_6x6_UNORM_BLOCK:
        case VK_FORMAT_ASTC_6x6_SRGB_BLOCK:
        case VK_FORMAT_ASTC_8x5_UNORM_BLOCK:
        case VK_FORMAT_ASTC_8x5_SRGB_BLOCK:
        case VK_FORMAT_ASTC_8x6_UNORM_BLOCK:
        case VK_FORMAT_ASTC_8x6_SRGB_BLOCK:
        case VK_FORMAT_ASTC_8x8_UNORM_BLOCK:
        case VK_FORMAT_ASTC_8x8_SRGB_BLOCK:
        case VK_FORMAT_ASTC_10x5_UNORM_BLOCK:
        case VK_FORMAT_ASTC_10x5_SRGB_BLOCK:
        case VK_FORMAT_ASTC_10x6_UNORM_BLOCK:
        case VK_FORMAT_ASTC_10x6_SRGB_BLOCK:
        case VK_FORMAT_ASTC_10x8_UNORM_BLOCK:
        case VK_FORMAT_ASTC_10x8_SRGB_BLOCK:
        case VK_FORMAT_ASTC_10x10_UNORM_BLOCK:
        case VK_FORMAT_ASTC_10x10_SRGB_BLOCK:
        case VK_FORMAT_ASTC_12x10_UNORM_BLOCK:
        case VK_FORMAT_ASTC_12x10_SRGB_BLOCK:
        case VK_FORMAT_ASTC_12x12_UNORM_BLOCK:
        case VK_FORMAT_ASTC_12x12_SRGB_BLOCK:
            return true;
        default:
            return false;
    }
}

VkResult getCompressedImageFormatProperties(VkFormat format, VkImageFormatProperties* pImageFormatProperties) {
    if (isCanDecompressFormat(format)) {
        pImageFormatProperties->maxExtent.width = 16384;
        pImageFormatProperties->maxExtent.height = 16384;
        pImageFormatProperties->maxExtent.depth = 1;
        pImageFormatProperties->maxMipLevels = 15;
        pImageFormatProperties->maxArrayLayers = 2048;
        pImageFormatProperties->sampleCounts = VK_SAMPLE_COUNT_1_BIT;
        pImageFormatProperties->maxResourceSize = 1u << 31;
        return VK_SUCCESS;
    }
    else return VK_ERROR_FORMAT_NOT_SUPPORTED;
}