#include "vulkan_renderer.h"
#include "mfsr_splat_spv.h"
#include "dde_colormap_msx_spv.h"

#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cstring>

#define VLOGI(...) __android_log_print(ANDROID_LOG_INFO, "ThermalVk", __VA_ARGS__)
#define VLOGW(...) __android_log_print(ANDROID_LOG_WARN, "ThermalVk", __VA_ARGS__)

namespace thermalcore {

namespace {

struct alignas(4) MfsrPushConstants {
    int32_t width;
    int32_t height;
    int32_t hrWidth;
    int32_t hrHeight;
    float dx;
    float dy;
    int32_t mfsrEnabled;
    int32_t resetAccum;
};

struct alignas(4) ComposePushConstants {
    int32_t hrWidth;
    int32_t hrHeight;
    int32_t paletteId;
    float spanMinC;
    float spanMaxC;
    float ddeStrength;
    int32_t hasNpuSr;
    float srAiBlend;
    int32_t isothermMode;
    float isoLowC;
    float isoHighC;
    int32_t msxMode;
    int32_t visWidth;
    int32_t visHeight;
    float msxStrength;
    float parallaxX;
    float parallaxY;
    float msxZoom;
};

constexpr size_t kMaxVisLumaBytes = 1280 * 960;

} // namespace

VulkanRenderer::~VulkanRenderer() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (window_) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
    destroyAllVulkan();
}

void VulkanRenderer::setSurface(ANativeWindow* window) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (window_ == window) return;

    destroySwapchainOnly();
    if (surface_ != VK_NULL_HANDLE && instance_ != VK_NULL_HANDLE) {
        vkDestroySurfaceKHR(instance_, surface_, nullptr);
        surface_ = VK_NULL_HANDLE;
    }
    if (window_) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }

    if (window) {
        ANativeWindow_acquire(window);
        window_ = window;
        winWidth_ = ANativeWindow_getWidth(window_);
        winHeight_ = ANativeWindow_getHeight(window_);
        swapDirty_ = true;
    }
}

void VulkanRenderer::onSurfaceResized(int width, int height) {
    std::lock_guard<std::mutex> lock(mutex_);
    winWidth_ = width;
    winHeight_ = height;
    swapDirty_ = true;
}

uint32_t VulkanRenderer::findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags props) {
    VkPhysicalDeviceMemoryProperties memProps{};
    vkGetPhysicalDeviceMemoryProperties(physDev_, &memProps);
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if ((typeBits & (1u << i)) && (memProps.memoryTypes[i].propertyFlags & props) == props) {
            return i;
        }
    }
    return UINT32_MAX;
}

bool VulkanRenderer::createBuffer(VkDeviceSize size, VkBufferUsageFlags usage, GpuBuffer& out) {
    VkBufferCreateInfo bci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bci.size = size;
    bci.usage = usage;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    if (vkCreateBuffer(device_, &bci, nullptr, &out.buf) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    vkGetBufferMemoryRequirements(device_, out.buf, &req);
    uint32_t memIdx = findMemoryType(
        req.memoryTypeBits,
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
    );
    if (memIdx == UINT32_MAX) return false;

    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = memIdx;
    if (vkAllocateMemory(device_, &mai, nullptr, &out.mem) != VK_SUCCESS) return false;
    if (vkBindBufferMemory(device_, out.buf, out.mem, 0) != VK_SUCCESS) return false;
    if (vkMapMemory(device_, out.mem, 0, size, 0, &out.mapped) != VK_SUCCESS) return false;
    out.size = size;
    std::memset(out.mapped, 0, size);
    return true;
}

void VulkanRenderer::destroyBuffer(GpuBuffer& b) {
    if (device_ == VK_NULL_HANDLE) return;
    if (b.mapped) {
        vkUnmapMemory(device_, b.mem);
        b.mapped = nullptr;
    }
    if (b.buf != VK_NULL_HANDLE) {
        vkDestroyBuffer(device_, b.buf, nullptr);
        b.buf = VK_NULL_HANDLE;
    }
    if (b.mem != VK_NULL_HANDLE) {
        vkFreeMemory(device_, b.mem, nullptr);
        b.mem = VK_NULL_HANDLE;
    }
}

bool VulkanRenderer::initVulkanDevice() {
    if (vkTriedInit_) return vkReady_;
    vkTriedInit_ = true;

    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "ThermalCore";
    app.apiVersion = VK_API_VERSION_1_1;

    const char* exts[] = {
        VK_KHR_SURFACE_EXTENSION_NAME,
        VK_KHR_ANDROID_SURFACE_EXTENSION_NAME
    };
    VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ici.pApplicationInfo = &app;
    ici.enabledExtensionCount = 2;
    ici.ppEnabledExtensionNames = exts;

    if (vkCreateInstance(&ici, nullptr, &instance_) != VK_SUCCESS) {
        VLOGW("vkCreateInstance failed; falling back to CPU blit");
        return false;
    }

    uint32_t devCount = 0;
    vkEnumeratePhysicalDevices(instance_, &devCount, nullptr);
    if (devCount == 0) return false;
    std::vector<VkPhysicalDevice> devs(devCount);
    vkEnumeratePhysicalDevices(instance_, &devCount, devs.data());

    physDev_ = devs[0];
    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(physDev_, &props);
    gpuName_ = props.deviceName;

    uint32_t qfCount = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(physDev_, &qfCount, nullptr);
    std::vector<VkQueueFamilyProperties> qfs(qfCount);
    vkGetPhysicalDeviceQueueFamilyProperties(physDev_, &qfCount, qfs.data());
    queueFamily_ = UINT32_MAX;
    for (uint32_t i = 0; i < qfCount; ++i) {
        if ((qfs[i].queueFlags & (VK_QUEUE_COMPUTE_BIT | VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_TRANSFER_BIT)) ==
            (VK_QUEUE_COMPUTE_BIT | VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_TRANSFER_BIT)) {
            queueFamily_ = i;
            break;
        }
    }
    if (queueFamily_ == UINT32_MAX) {
        for (uint32_t i = 0; i < qfCount; ++i) {
            if ((qfs[i].queueFlags & VK_QUEUE_COMPUTE_BIT) && (qfs[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) {
                queueFamily_ = i;
                break;
            }
        }
    }
    if (queueFamily_ == UINT32_MAX) return false;

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    qci.queueFamilyIndex = queueFamily_;
    qci.queueCount = 1;
    qci.pQueuePriorities = &prio;

    const char* devExts[] = { VK_KHR_SWAPCHAIN_EXTENSION_NAME };
    VkDeviceCreateInfo dci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;
    dci.enabledExtensionCount = 1;
    dci.ppEnabledExtensionNames = devExts;
    if (vkCreateDevice(physDev_, &dci, nullptr, &device_) != VK_SUCCESS) {
        VLOGW("vkCreateDevice failed");
        return false;
    }

    vkGetDeviceQueue(device_, queueFamily_, 0, &queue_);

    VkCommandPoolCreateInfo cpci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    cpci.queueFamilyIndex = queueFamily_;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    if (vkCreateCommandPool(device_, &cpci, nullptr, &cmdPool_) != VK_SUCCESS) return false;

    VkCommandBufferAllocateInfo cbai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    cbai.commandPool = cmdPool_;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (vkAllocateCommandBuffers(device_, &cbai, &cmdBuf_) != VK_SUCCESS) return false;

    VkFenceCreateInfo fci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    if (vkCreateFence(device_, &fci, nullptr, &fence_) != VK_SUCCESS) return false;

    if (!initComputeResources()) {
        VLOGW("Vulkan compute resource creation failed");
        destroyAllVulkan();
        return false;
    }

    vkReady_ = true;
    VLOGI("Vulkan 1.1+ compute pipeline ready on %s", gpuName_.c_str());
    return true;
}

bool VulkanRenderer::initComputeResources() {
    if (!createBuffer(kPixelCount * sizeof(float), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, bufTempIn_)) return false;
    if (!createBuffer(kHrPixelCount * 2 * sizeof(float), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, bufAccum_)) return false;
    if (!createBuffer(kHrPixelCount * sizeof(float), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, bufHrTemp_)) return false;
    if (!createBuffer(kHrPixelCount * sizeof(float), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, bufNpuSr_)) return false;
    if (!createBuffer(kMaxVisLumaBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, bufVisLuma_)) return false;

    VkImageCreateInfo ici{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ici.imageType = VK_IMAGE_TYPE_2D;
    ici.format = VK_FORMAT_R8G8B8A8_UNORM;
    ici.extent = {kHrWidth, kHrHeight, 1};
    ici.mipLevels = 1;
    ici.arrayLayers = 1;
    ici.samples = VK_SAMPLE_COUNT_1_BIT;
    ici.tiling = VK_IMAGE_TILING_OPTIMAL;
    ici.usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    if (vkCreateImage(device_, &ici, nullptr, &hrImage_) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    vkGetImageMemoryRequirements(device_, hrImage_, &req);
    uint32_t memIdx = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (memIdx == UINT32_MAX) return false;
    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = memIdx;
    if (vkAllocateMemory(device_, &mai, nullptr, &hrImageMem_) != VK_SUCCESS) return false;
    if (vkBindImageMemory(device_, hrImage_, hrImageMem_, 0) != VK_SUCCESS) return false;

    VkImageViewCreateInfo vci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    vci.image = hrImage_;
    vci.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vci.format = VK_FORMAT_R8G8B8A8_UNORM;
    vci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (vkCreateImageView(device_, &vci, nullptr, &hrImageView_) != VK_SUCCESS) return false;

    VkDescriptorPoolSize sizes[] = {
        {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 6},
        {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1}
    };
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 2;
    dpci.poolSizeCount = 2;
    dpci.pPoolSizes = sizes;
    if (vkCreateDescriptorPool(device_, &dpci, nullptr, &descPool_) != VK_SUCCESS) return false;

    // Layout 1: 3 storage buffers
    VkDescriptorSetLayoutBinding b1[3]{};
    for (uint32_t i = 0; i < 3; ++i) {
        b1[i].binding = i;
        b1[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        b1[i].descriptorCount = 1;
        b1[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayoutCreateInfo dlci1{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dlci1.bindingCount = 3;
    dlci1.pBindings = b1;
    if (vkCreateDescriptorSetLayout(device_, &dlci1, nullptr, &descLayout1_) != VK_SUCCESS) return false;

    // Layout 2: 3 storage buffers + 1 storage image
    VkDescriptorSetLayoutBinding b2[4]{};
    for (uint32_t i = 0; i < 3; ++i) {
        b2[i].binding = i;
        b2[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        b2[i].descriptorCount = 1;
        b2[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    b2[3].binding = 3;
    b2[3].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    b2[3].descriptorCount = 1;
    b2[3].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    VkDescriptorSetLayoutCreateInfo dlci2{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dlci2.bindingCount = 4;
    dlci2.pBindings = b2;
    if (vkCreateDescriptorSetLayout(device_, &dlci2, nullptr, &descLayout2_) != VK_SUCCESS) return false;

    VkDescriptorSetLayout layouts[2] = {descLayout1_, descLayout2_};
    VkDescriptorSet sets[2]{};
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = descPool_;
    dsai.descriptorSetCount = 2;
    dsai.pSetLayouts = layouts;
    if (vkAllocateDescriptorSets(device_, &dsai, sets) != VK_SUCCESS) return false;
    descSet1_ = sets[0];
    descSet2_ = sets[1];

    VkDescriptorBufferInfo bi1[3] = {
        {bufTempIn_.buf, 0, bufTempIn_.size},
        {bufAccum_.buf, 0, bufAccum_.size},
        {bufHrTemp_.buf, 0, bufHrTemp_.size}
    };
    VkWriteDescriptorSet ws1[3]{};
    for (uint32_t i = 0; i < 3; ++i) {
        ws1[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        ws1[i].dstSet = descSet1_;
        ws1[i].dstBinding = i;
        ws1[i].descriptorCount = 1;
        ws1[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        ws1[i].pBufferInfo = &bi1[i];
    }
    vkUpdateDescriptorSets(device_, 3, ws1, 0, nullptr);

    VkDescriptorBufferInfo bi2[3] = {
        {bufHrTemp_.buf, 0, bufHrTemp_.size},
        {bufNpuSr_.buf, 0, bufNpuSr_.size},
        {bufVisLuma_.buf, 0, bufVisLuma_.size}
    };
    VkDescriptorImageInfo ii2{VK_NULL_HANDLE, hrImageView_, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet ws2[4]{};
    for (uint32_t i = 0; i < 3; ++i) {
        ws2[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        ws2[i].dstSet = descSet2_;
        ws2[i].dstBinding = i;
        ws2[i].descriptorCount = 1;
        ws2[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        ws2[i].pBufferInfo = &bi2[i];
    }
    ws2[3].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    ws2[3].dstSet = descSet2_;
    ws2[3].dstBinding = 3;
    ws2[3].descriptorCount = 1;
    ws2[3].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    ws2[3].pImageInfo = &ii2;
    vkUpdateDescriptorSets(device_, 4, ws2, 0, nullptr);

    auto makeComputePipeline = [&](
        const uint32_t* spvWords,
        size_t spvBytes,
        VkDescriptorSetLayout dsl,
        uint32_t pcBytes,
        VkPipelineLayout& outLayout,
        VkPipeline& outPipe
    ) -> bool {
        VkShaderModuleCreateInfo smci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        smci.codeSize = spvBytes;
        smci.pCode = spvWords;
        VkShaderModule sm = VK_NULL_HANDLE;
        if (vkCreateShaderModule(device_, &smci, nullptr, &sm) != VK_SUCCESS) return false;

        VkPushConstantRange pcr{VK_SHADER_STAGE_COMPUTE_BIT, 0, pcBytes};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 1;
        plci.pSetLayouts = &dsl;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (vkCreatePipelineLayout(device_, &plci, nullptr, &outLayout) != VK_SUCCESS) {
            vkDestroyShaderModule(device_, sm, nullptr);
            return false;
        }

        VkComputePipelineCreateInfo cpci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
        cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
        cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        cpci.stage.module = sm;
        cpci.stage.pName = "main";
        cpci.layout = outLayout;
        VkResult r = vkCreateComputePipelines(device_, VK_NULL_HANDLE, 1, &cpci, nullptr, &outPipe);
        vkDestroyShaderModule(device_, sm, nullptr);
        return r == VK_SUCCESS;
    };

    if (!makeComputePipeline(kMfsrSplatSpv, sizeof(kMfsrSplatSpv), descLayout1_, sizeof(MfsrPushConstants), pipeLayout1_, pipe1_)) return false;
    if (!makeComputePipeline(kDdeColormapMsxSpv, sizeof(kDdeColormapMsxSpv), descLayout2_, sizeof(ComposePushConstants), pipeLayout2_, pipe2_)) return false;
    return true;
}

bool VulkanRenderer::recreateSurfaceAndSwapchain() {
    if (!window_ || !vkReady_) return false;
    vkDeviceWaitIdle(device_);
    destroySwapchainOnly();

    if (surface_ == VK_NULL_HANDLE) {
        VkAndroidSurfaceCreateInfoKHR asci{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
        asci.window = window_;
        if (vkCreateAndroidSurfaceKHR(instance_, &asci, nullptr, &surface_) != VK_SUCCESS) {
            return false;
        }
    }

    VkBool32 supported = VK_FALSE;
    vkGetPhysicalDeviceSurfaceSupportKHR(physDev_, queueFamily_, surface_, &supported);
    if (!supported) return false;

    VkSurfaceCapabilitiesKHR caps{};
    vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physDev_, surface_, &caps);
    uint32_t fmtCount = 0;
    vkGetPhysicalDeviceSurfaceFormatsKHR(physDev_, surface_, &fmtCount, nullptr);
    std::vector<VkSurfaceFormatKHR> fmts(fmtCount);
    if (fmtCount > 0) vkGetPhysicalDeviceSurfaceFormatsKHR(physDev_, surface_, &fmtCount, fmts.data());

    VkSurfaceFormatKHR chosen = fmts.empty() ? VkSurfaceFormatKHR{VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR} : fmts[0];
    for (const auto& f : fmts) {
        if (f.format == VK_FORMAT_R8G8B8A8_UNORM) { chosen = f; break; }
    }
    swapFormat_ = chosen.format;

    if (caps.currentExtent.width != UINT32_MAX && caps.currentExtent.width > 0) {
        swapExtent_ = caps.currentExtent;
    } else {
        swapExtent_.width = std::clamp(static_cast<uint32_t>(std::max(1, winWidth_)), caps.minImageExtent.width, caps.maxImageExtent.width);
        swapExtent_.height = std::clamp(static_cast<uint32_t>(std::max(1, winHeight_)), caps.minImageExtent.height, caps.maxImageExtent.height);
    }

    uint32_t imgCount = std::max(2u, caps.minImageCount);
    if (caps.maxImageCount > 0 && imgCount > caps.maxImageCount) imgCount = caps.maxImageCount;

    VkSwapchainCreateInfoKHR sci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
    sci.surface = surface_;
    sci.minImageCount = imgCount;
    sci.imageFormat = chosen.format;
    sci.imageColorSpace = chosen.colorSpace;
    sci.imageExtent = swapExtent_;
    sci.imageArrayLayers = 1;
    sci.imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
    sci.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
    sci.preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    sci.compositeAlpha = VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    if (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) {
        sci.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    }
    sci.presentMode = VK_PRESENT_MODE_FIFO_KHR;
    sci.clipped = VK_TRUE;

    if (vkCreateSwapchainKHR(device_, &sci, nullptr, &swapchain_) != VK_SUCCESS) {
        return false;
    }

    uint32_t scCount = 0;
    vkGetSwapchainImagesKHR(device_, swapchain_, &scCount, nullptr);
    swapImages_.resize(scCount);
    vkGetSwapchainImagesKHR(device_, swapchain_, &scCount, swapImages_.data());
    swapDirty_ = false;
    return true;
}

void VulkanRenderer::destroySwapchainOnly() {
    if (device_ == VK_NULL_HANDLE) return;
    if (swapchain_ != VK_NULL_HANDLE) {
        vkDeviceWaitIdle(device_);
        vkDestroySwapchainKHR(device_, swapchain_, nullptr);
        swapchain_ = VK_NULL_HANDLE;
    }
    swapImages_.clear();
}

void VulkanRenderer::destroyAllVulkan() {
    if (device_ != VK_NULL_HANDLE) {
        vkDeviceWaitIdle(device_);
        destroySwapchainOnly();
        if (pipe1_ != VK_NULL_HANDLE) { vkDestroyPipeline(device_, pipe1_, nullptr); pipe1_ = VK_NULL_HANDLE; }
        if (pipe2_ != VK_NULL_HANDLE) { vkDestroyPipeline(device_, pipe2_, nullptr); pipe2_ = VK_NULL_HANDLE; }
        if (pipeLayout1_ != VK_NULL_HANDLE) { vkDestroyPipelineLayout(device_, pipeLayout1_, nullptr); pipeLayout1_ = VK_NULL_HANDLE; }
        if (pipeLayout2_ != VK_NULL_HANDLE) { vkDestroyPipelineLayout(device_, pipeLayout2_, nullptr); pipeLayout2_ = VK_NULL_HANDLE; }
        if (descLayout1_ != VK_NULL_HANDLE) { vkDestroyDescriptorSetLayout(device_, descLayout1_, nullptr); descLayout1_ = VK_NULL_HANDLE; }
        if (descLayout2_ != VK_NULL_HANDLE) { vkDestroyDescriptorSetLayout(device_, descLayout2_, nullptr); descLayout2_ = VK_NULL_HANDLE; }
        if (descPool_ != VK_NULL_HANDLE) { vkDestroyDescriptorPool(device_, descPool_, nullptr); descPool_ = VK_NULL_HANDLE; }
        if (hrImageView_ != VK_NULL_HANDLE) { vkDestroyImageView(device_, hrImageView_, nullptr); hrImageView_ = VK_NULL_HANDLE; }
        if (hrImage_ != VK_NULL_HANDLE) { vkDestroyImage(device_, hrImage_, nullptr); hrImage_ = VK_NULL_HANDLE; }
        if (hrImageMem_ != VK_NULL_HANDLE) { vkFreeMemory(device_, hrImageMem_, nullptr); hrImageMem_ = VK_NULL_HANDLE; }
        destroyBuffer(bufTempIn_);
        destroyBuffer(bufAccum_);
        destroyBuffer(bufHrTemp_);
        destroyBuffer(bufNpuSr_);
        destroyBuffer(bufVisLuma_);
        if (fence_ != VK_NULL_HANDLE) { vkDestroyFence(device_, fence_, nullptr); fence_ = VK_NULL_HANDLE; }
        if (cmdPool_ != VK_NULL_HANDLE) { vkDestroyCommandPool(device_, cmdPool_, nullptr); cmdPool_ = VK_NULL_HANDLE; }
        vkDestroyDevice(device_, nullptr);
        device_ = VK_NULL_HANDLE;
    }
    if (surface_ != VK_NULL_HANDLE && instance_ != VK_NULL_HANDLE) {
        vkDestroySurfaceKHR(instance_, surface_, nullptr);
        surface_ = VK_NULL_HANDLE;
    }
    if (instance_ != VK_NULL_HANDLE) {
        vkDestroyInstance(instance_, nullptr);
        instance_ = VK_NULL_HANDLE;
    }
    vkReady_ = false;
}

void VulkanRenderer::renderCpuFallback(
    const float* temp256x192,
    const float* npuSr512x384,
    bool hasNpuSr,
    const uint8_t* visLuma,
    int visWidth,
    int visHeight,
    const RenderSettings& cfg,
    const RadiometrySnapshot& snap,
    RollingMfsrRef& cpuRef
) {
    if (!window_) return;
    if (cpuFallbackRgba_.size() != kHrPixelCount) {
        cpuFallbackRgba_.resize(kHrPixelCount);
    }
    cpuRef.splatAndRenderRgba(
        temp256x192,
        hasNpuSr ? npuSr512x384 : nullptr,
        visLuma,
        visWidth,
        visHeight,
        cfg,
        snap,
        cpuFallbackRgba_.data()
    );

    ANativeWindow_Buffer buf{};
    if (ANativeWindow_lock(window_, &buf, nullptr) == 0) {
        uint32_t* dstBase = static_cast<uint32_t*>(buf.bits);
        for (int y = 0; y < buf.height; ++y) {
            const int sy = (y * kHrHeight) / std::max(1, buf.height);
            uint32_t* rowDst = dstBase + y * buf.stride;
            const uint32_t* rowSrc = cpuFallbackRgba_.data() + sy * kHrWidth;
            for (int x = 0; x < buf.width; ++x) {
                const int sx = (x * kHrWidth) / std::max(1, buf.width);
                rowDst[x] = rowSrc[sx];
            }
        }
        ANativeWindow_unlockAndPost(window_);
    }
}

void VulkanRenderer::renderFrame(
    const float* temp256x192,
    const float* npuSr512x384,
    bool hasNpuSr,
    const uint8_t* visLuma,
    int visWidth,
    int visHeight,
    const AlignmentShift& shift,
    bool resetAccum,
    const RenderSettings& cfg,
    const RadiometrySnapshot& snap,
    RollingMfsrRef& cpuRef
) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!window_ || !temp256x192) return;

    auto tStart = std::chrono::steady_clock::now();

    if (!initVulkanDevice()) {
        renderCpuFallback(temp256x192, npuSr512x384, hasNpuSr, visLuma, visWidth, visHeight, cfg, snap, cpuRef);
        auto tEnd = std::chrono::steady_clock::now();
        lastRenderMs_ = std::chrono::duration<float, std::milli>(tEnd - tStart).count();
        return;
    }

    if (swapDirty_ || swapchain_ == VK_NULL_HANDLE) {
        if (!recreateSurfaceAndSwapchain()) {
            renderCpuFallback(temp256x192, npuSr512x384, hasNpuSr, visLuma, visWidth, visHeight, cfg, snap, cpuRef);
            return;
        }
    }

    uint32_t imgIdx = 0;
    VkResult acq = vkAcquireNextImageKHR(device_, swapchain_, 100000000ull, VK_NULL_HANDLE, fence_, &imgIdx);
    if (acq == VK_ERROR_OUT_OF_DATE_KHR || acq == VK_SUBOPTIMAL_KHR) {
        vkWaitForFences(device_, 1, &fence_, VK_TRUE, UINT64_MAX);
        vkResetFences(device_, 1, &fence_);
        swapDirty_ = true;
        if (!recreateSurfaceAndSwapchain()) return;
        acq = vkAcquireNextImageKHR(device_, swapchain_, 100000000ull, VK_NULL_HANDLE, fence_, &imgIdx);
    }
    if (acq != VK_SUCCESS) return;
    vkWaitForFences(device_, 1, &fence_, VK_TRUE, UINT64_MAX);
    vkResetFences(device_, 1, &fence_);

    // Upload buffers via host-coherent mapped pointers
    std::memcpy(bufTempIn_.mapped, temp256x192, kPixelCount * sizeof(float));
    if (hasNpuSr && npuSr512x384) {
        std::memcpy(bufNpuSr_.mapped, npuSr512x384, kHrPixelCount * sizeof(float));
    }
    if (visLuma && visWidth > 0 && visHeight > 0 && cfg.msxMode != MsxMode::Off) {
        size_t copyBytes = std::min(static_cast<size_t>(visWidth) * visHeight, kMaxVisLumaBytes);
        std::memcpy(bufVisLuma_.mapped, visLuma, copyBytes);
    }

    vkResetCommandBuffer(cmdBuf_, 0);
    VkCommandBufferBeginInfo cbbi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    cbbi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(cmdBuf_, &cbbi);

    // 1. MFSR compute pass
    MfsrPushConstants mpc{};
    mpc.width = kWidth;
    mpc.height = kHeight;
    mpc.hrWidth = kHrWidth;
    mpc.hrHeight = kHrHeight;
    mpc.dx = shift.dx;
    mpc.dy = shift.dy;
    mpc.mfsrEnabled = cfg.mfsrEnabled ? 1 : 0;
    mpc.resetAccum = resetAccum ? 1 : 0;

    vkCmdBindPipeline(cmdBuf_, VK_PIPELINE_BIND_POINT_COMPUTE, pipe1_);
    vkCmdBindDescriptorSets(cmdBuf_, VK_PIPELINE_BIND_POINT_COMPUTE, pipeLayout1_, 0, 1, &descSet1_, 0, nullptr);
    vkCmdPushConstants(cmdBuf_, pipeLayout1_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(mpc), &mpc);
    vkCmdDispatch(cmdBuf_, (kHrWidth + 15) / 16, (kHrHeight + 15) / 16, 1);

    // Barrier: HrTempOut -> HrTempIn, transition hrImage_ to GENERAL
    VkMemoryBarrier mb{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
    mb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    mb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;

    VkImageMemoryBarrier imb1{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    imb1.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    imb1.srcAccessMask = 0;
    imb1.dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    imb1.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    imb1.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    imb1.image = hrImage_;
    imb1.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmdBuf_, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1, &mb, 0, nullptr, 1, &imb1);

    // 2. DDE + Colormap + Isotherm + NPU blend + MSX compute pass
    const float sMin = cfg.autoSpan ? snap.minTempC : cfg.manualMinC;
    const float sMax = cfg.autoSpan
        ? std::max(snap.minTempC + 0.25f, snap.maxTempC)
        : std::max(cfg.manualMinC + 0.25f, cfg.manualMaxC);

    ComposePushConstants cpc{};
    cpc.hrWidth = kHrWidth;
    cpc.hrHeight = kHrHeight;
    cpc.paletteId = static_cast<int32_t>(cfg.palette);
    cpc.spanMinC = sMin;
    cpc.spanMaxC = sMax;
    cpc.ddeStrength = cfg.ddeStrength;
    cpc.hasNpuSr = hasNpuSr ? 1 : 0;
    cpc.srAiBlend = cfg.srAiBlend;
    cpc.isothermMode = static_cast<int32_t>(cfg.isothermMode);
    cpc.isoLowC = cfg.isothermLowC;
    cpc.isoHighC = cfg.isothermHighC;
    cpc.msxMode = static_cast<int32_t>(cfg.msxMode);
    cpc.visWidth = visWidth;
    cpc.visHeight = visHeight;
    cpc.msxStrength = cfg.msxStrength;
    cpc.parallaxX = cfg.parallaxX;
    cpc.parallaxY = cfg.parallaxY;
    cpc.msxZoom = cfg.msxZoom;

    vkCmdBindPipeline(cmdBuf_, VK_PIPELINE_BIND_POINT_COMPUTE, pipe2_);
    vkCmdBindDescriptorSets(cmdBuf_, VK_PIPELINE_BIND_POINT_COMPUTE, pipeLayout2_, 0, 1, &descSet2_, 0, nullptr);
    vkCmdPushConstants(cmdBuf_, pipeLayout2_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(cpc), &cpc);
    vkCmdDispatch(cmdBuf_, (kHrWidth + 15) / 16, (kHrHeight + 15) / 16, 1);

    // 3. Blit 512x384 hrImage_ -> swapchain image
    VkImageMemoryBarrier preBlit[2]{};
    preBlit[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    preBlit[0].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    preBlit[0].dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
    preBlit[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    preBlit[0].newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    preBlit[0].image = hrImage_;
    preBlit[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    preBlit[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    preBlit[1].srcAccessMask = 0;
    preBlit[1].dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    preBlit[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    preBlit[1].newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    preBlit[1].image = swapImages_[imgIdx];
    preBlit[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    vkCmdPipelineBarrier(cmdBuf_, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 2, preBlit);

    VkImageBlit blit{};
    blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.srcOffsets[1] = {kHrWidth, kHrHeight, 1};
    blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.dstOffsets[1] = {static_cast<int32_t>(swapExtent_.width), static_cast<int32_t>(swapExtent_.height), 1};
    vkCmdBlitImage(cmdBuf_, hrImage_, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, swapImages_[imgIdx], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, VK_FILTER_LINEAR);

    VkImageMemoryBarrier toPresent{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    toPresent.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    toPresent.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    toPresent.dstAccessMask = 0;
    toPresent.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    toPresent.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    toPresent.image = swapImages_[imgIdx];
    toPresent.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmdBuf_, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, nullptr, 0, nullptr, 1, &toPresent);

    vkEndCommandBuffer(cmdBuf_);

    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmdBuf_;
    if (vkQueueSubmit(queue_, 1, &si, fence_) == VK_SUCCESS) {
        vkWaitForFences(device_, 1, &fence_, VK_TRUE, UINT64_MAX);
        vkResetFences(device_, 1, &fence_);

        VkPresentInfoKHR pi{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        pi.swapchainCount = 1;
        pi.pSwapchains = &swapchain_;
        pi.pImageIndices = &imgIdx;
        VkResult pr = vkQueuePresentKHR(queue_, &pi);
        if (pr == VK_ERROR_OUT_OF_DATE_KHR || pr == VK_SUBOPTIMAL_KHR) {
            swapDirty_ = true;
        }
    }

    auto tEnd = std::chrono::steady_clock::now();
    lastRenderMs_ = std::chrono::duration<float, std::milli>(tEnd - tStart).count();
}

} // namespace thermalcore
