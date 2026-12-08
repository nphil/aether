#pragma once

#include <android/native_window.h>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#include "../core/mfsr_ref.h"
#include "../core/radiometry.h"

namespace thermalcore {

class VulkanRenderer {
public:
    VulkanRenderer() = default;
    ~VulkanRenderer();

    void setSurface(ANativeWindow* window);
    void onSurfaceResized(int width, int height);

    bool isVulkanActive() const { return vkReady_; }
    std::string gpuName() const { return gpuName_; }
    float lastRenderMs() const { return lastRenderMs_; }

    // Renders a frame to the currently attached ANativeWindow (Vulkan GPU path when available,
    // automatic ANativeWindow CPU fallback otherwise). Thread-safe via internal mutex.
    void renderFrame(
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
    );

private:
    std::mutex mutex_;
    ANativeWindow* window_ = nullptr;
    int winWidth_ = 0;
    int winHeight_ = 0;

    bool vkTriedInit_ = false;
    bool vkReady_ = false;
    std::string gpuName_ = "Uninitialized";
    float lastRenderMs_ = 0.0f;

    VkInstance instance_ = VK_NULL_HANDLE;
    VkPhysicalDevice physDev_ = VK_NULL_HANDLE;
    VkDevice device_ = VK_NULL_HANDLE;
    VkQueue queue_ = VK_NULL_HANDLE;
    uint32_t queueFamily_ = 0;
    VkCommandPool cmdPool_ = VK_NULL_HANDLE;
    VkCommandBuffer cmdBuf_ = VK_NULL_HANDLE;
    VkFence fence_ = VK_NULL_HANDLE;

    VkSurfaceKHR surface_ = VK_NULL_HANDLE;
    VkSwapchainKHR swapchain_ = VK_NULL_HANDLE;
    VkFormat swapFormat_ = VK_FORMAT_R8G8B8A8_UNORM;
    VkExtent2D swapExtent_{};
    std::vector<VkImage> swapImages_;
    bool swapDirty_ = false;

    // Storage buffers & image
    struct GpuBuffer {
        VkBuffer buf = VK_NULL_HANDLE;
        VkDeviceMemory mem = VK_NULL_HANDLE;
        void* mapped = nullptr;
        VkDeviceSize size = 0;
    };
    GpuBuffer bufTempIn_{};
    GpuBuffer bufAccum_{};
    GpuBuffer bufHrTemp_{};
    GpuBuffer bufNpuSr_{};
    GpuBuffer bufVisLuma_{};

    VkImage hrImage_ = VK_NULL_HANDLE;
    VkDeviceMemory hrImageMem_ = VK_NULL_HANDLE;
    VkImageView hrImageView_ = VK_NULL_HANDLE;

    VkDescriptorPool descPool_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout descLayout1_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout descLayout2_ = VK_NULL_HANDLE;
    VkDescriptorSet descSet1_ = VK_NULL_HANDLE;
    VkDescriptorSet descSet2_ = VK_NULL_HANDLE;
    VkPipelineLayout pipeLayout1_ = VK_NULL_HANDLE;
    VkPipelineLayout pipeLayout2_ = VK_NULL_HANDLE;
    VkPipeline pipe1_ = VK_NULL_HANDLE;
    VkPipeline pipe2_ = VK_NULL_HANDLE;

    std::vector<uint32_t> cpuFallbackRgba_;

    bool initVulkanDevice();
    bool initComputeResources();
    bool recreateSurfaceAndSwapchain();
    void destroySwapchainOnly();
    void destroyAllVulkan();

    bool createBuffer(VkDeviceSize size, VkBufferUsageFlags usage, GpuBuffer& out);
    void destroyBuffer(GpuBuffer& b);
    uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags props);

    void renderCpuFallback(
        const float* temp256x192,
        const float* npuSr512x384,
        bool hasNpuSr,
        const uint8_t* visLuma,
        int visWidth,
        int visHeight,
        const RenderSettings& cfg,
        const RadiometrySnapshot& snap,
        RollingMfsrRef& cpuRef
    );
};

} // namespace thermalcore
