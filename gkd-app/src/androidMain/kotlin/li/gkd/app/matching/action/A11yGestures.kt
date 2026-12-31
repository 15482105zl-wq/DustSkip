package li.gkd.app.matching.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import li.gkd.app.logging.LogUtils
import kotlinx.coroutines.withContext
import li.gkd.app.matching.diagnostics.observeActionOperation

/**
 * The system owns a submitted gesture. Cancelling its caller cannot retract it: keep the input lane
 * occupied until the completion/cancellation callback arrives.
 */
suspend fun AccessibilityService.awaitGesture(gesture: GestureDescription): Boolean {
    currentCoroutineContext().ensureActive()
    val result = withContext(NonCancellable) { dispatchAndAwaitGesture(gesture) }
    currentCoroutineContext().ensureActive()
    return result == GestureSegmentResult.Completed
}

private suspend fun AccessibilityService.dispatchAndAwaitGesture(
    gesture: GestureDescription,
): GestureSegmentResult {
    val capabilities = serviceInfo?.capabilities ?: 0
    if (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES == 0) {
        return GestureSegmentResult.Rejected
    }
    val finished = CompletableDeferred<GestureSegmentResult>()
    val submitted =
        observeActionOperation("AccessibilityService.dispatchGesture") {
            dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) {
                        finished.complete(GestureSegmentResult.Completed)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription) {
                        finished.complete(GestureSegmentResult.Cancelled)
                    }
                },
                null,
            )
        }
    if (!submitted) return GestureSegmentResult.Rejected
    // 回调永不到达（系统手势通道卡死/服务半死）时不能永久
    // 占住输入车道：按手势时长+3 秒超时放行后续匹配。
    // 手势已提交给系统、很可能已物理执行，记账口径与完成
    // 回调对齐按 Completed 算，不因回调丢失漏记冷却/次数。
    val timeoutMs = gestureWaitTimeoutMs(gestureDurationMs(gesture))
    return observeActionOperation("GestureCallbackWait") {
        withTimeoutOrNull(timeoutMs) { finished.await() }
            ?: run {
                LogUtils.w(
                    "Accessibility gesture callback timeout " +
                        "${timeoutMs}ms, counting as completed",
                )
                GestureSegmentResult.Completed
            }
    }
}

suspend fun AccessibilityService.awaitSwipe(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    durationMillis: Long,
): Boolean =
    continuousSwipe<GestureDescription.StrokeDescription>(
        startX,
        startY,
        endX,
        endY,
        durationMillis,
        create = { previous, segment ->
            val path =
                Path().apply {
                    moveTo(segment.start.x.toFloat(), segment.start.y.toFloat())
                    if (segment.start != segment.end)
                        lineTo(segment.end.x.toFloat(), segment.end.y.toFloat())
                }
            previous?.continueStroke(path, 0, segment.durationMillis, segment.continues)
                ?: GestureDescription.StrokeDescription(
                    path,
                    0,
                    segment.durationMillis,
                    segment.continues,
                )
        },
        dispatch = { dispatchAndAwaitGesture(GestureDescription.Builder().addStroke(it).build()) },
    )

/** 手势总时长（各笔画 startTime+duration 的最大值，取不到按 0）。 */
private fun gestureDurationMs(gesture: GestureDescription): Long =
    try {
        (0 until gesture.strokeCount).maxOfOrNull { i ->
            val stroke = gesture.getStroke(i)
            stroke.startTime + stroke.duration
        } ?: 0L
    } catch (e: Exception) {
        0L
    }
