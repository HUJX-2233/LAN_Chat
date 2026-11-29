package com.lanchat.protocol.transport

import kotlin.random.Random

/**
 * 应用内弱网开关（test-plan.md §6）：固定随机种子，结果可复现。
 * 只在 Debug 构建注入；Release 必须传 null。
 */
class FaultInjector(
    val dropRate: Double = 0.0,
    val duplicateRate: Double = 0.0,
    val extraDelayMs: Long = 0,
    seed: Long = 42L,
) {
    private val random = Random(seed)

    init {
        require(dropRate in 0.0..1.0) { "dropRate 必须在 0..1" }
        require(duplicateRate in 0.0..1.0) { "duplicateRate 必须在 0..1" }
        require(extraDelayMs >= 0) { "extraDelayMs 不能为负" }
    }

    @Synchronized
    fun shouldDrop(): Boolean = dropRate > 0.0 && random.nextDouble() < dropRate

    @Synchronized
    fun shouldDuplicate(): Boolean = duplicateRate > 0.0 && random.nextDouble() < duplicateRate
}
