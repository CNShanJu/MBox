package com.github.tvbox.osc.player.api

/**
 * 自定义过滤规则的合并结果（导入规则时给界面出结果文案用）。
 *
 * @property added 本次新增并写入的条数
 * @property duplicated 与现有规则重复、未写入的条数
 * @property overflow 因总量达到上限、未写入的条数
 * @property total 合并后的总条数
 */
data class PurifyMergeResult(
    val added: Int,
    val duplicated: Int,
    val overflow: Int,
    val total: Int
)
