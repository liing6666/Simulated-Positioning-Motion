package com.vincenthzr.locationspoofer.data.model

/**
 * 已保存的路线。
 *
 * [id] 是数据库主键，编辑后覆盖保存、精确删除都靠它；
 * 旧代码按名称查找实体，同名路线会误删。
 */
data class SavedRoute(
    val name: String,
    val points: List<RoutePoint>,
    val id: Long = 0,
    val timestamp: Long = 0
)
