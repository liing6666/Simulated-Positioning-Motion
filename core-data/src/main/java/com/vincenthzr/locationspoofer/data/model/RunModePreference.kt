package com.vincenthzr.locationspoofer.data.model

/** 运行模式偏好：默认自动判定，可在设置中手动切换 */
enum class RunModePreference {
    /** 自动：LSPosed 已激活 → Root 模式；否则 → 免root模式 */
    AUTO,

    /** 强制 Root + LSPosed 模式（无 Root 时自动回退免root） */
    ROOT,

    /** 强制免root模式（系统模拟位置 + 可选 Shizuku 辅助） */
    NO_ROOT;

    companion object {
        fun fromStored(value: String?): RunModePreference =
            values().firstOrNull { it.name == value } ?: AUTO

        /**
         * 计算当前实际生效的“是否免root模式”。
         *
         * @param bypassedFromGuide 用户在引导页点了“以此模式进入”，本次会话按免root模式运行
         */
        fun resolveNoRoot(
            preference: RunModePreference,
            hasRoot: Boolean,
            lsposedActive: Boolean,
            bypassedFromGuide: Boolean = false
        ): Boolean = when {
            !hasRoot -> true
            preference == NO_ROOT -> true
            bypassedFromGuide && !lsposedActive -> true
            preference == ROOT -> false
            else -> !lsposedActive
        }
    }
}
