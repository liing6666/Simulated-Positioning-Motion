package com.vincenthzr.locationspoofer.utils

/** 项目仓库地址的唯一出处（应用内 GitHub 跳转、适配进度拉取、仓库更新时间查询共用） */
object RepoInfo {
    const val OWNER = "liing6666"
    const val NAME = "Simulated-Positioning-Motion"
    const val URL = "https://github.com/$OWNER/$NAME"
    const val RAW_MAIN = "https://raw.githubusercontent.com/$OWNER/$NAME/main/"
    const val RAW_GRADLE_PROPERTIES = RAW_MAIN + "gradle.properties"
    const val JSDELIVR_MAIN = "https://cdn.jsdelivr.net/gh/$OWNER/$NAME@main/"
    const val API = "https://api.github.com/repos/$OWNER/$NAME"
}
