package helium314.keyboard.event

import android.view.HapticFeedbackConstants

enum class HapticEvent(@JvmField val feedbackConstant: Int, @JvmField val allowCustomDuration: Boolean) {
    NO_HAPTICS(HapticFeedbackConstants.NO_HAPTICS, false),
    KEY_PRESS(HapticFeedbackConstants.KEYBOARD_TAP, true),
    // 鯨魚鍵盤 v1.0.2 (DESIGN.md v1.0.2-2.5): Shift toggle. A distinct tick so a Shift
    // press feels different from a normal key press; routed to Haptics.tick() by
    // AudioAndHapticFeedbackManager, the same single Haptics entry as everything else
    // (no second vibration entry). allowCustomDuration is false on purpose: a custom
    // keypress duration must not swallow the toggle tick. The feedbackConstant is
    // unused (dispatch is by enum value); CLOCK_TICK mirrors GESTURE_MOVE.
    KEY_TOGGLE(HapticFeedbackConstants.CLOCK_TICK, false),
//    KEY_RELEASE(
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
//            HapticFeedbackConstants.KEYBOARD_RELEASE
//        } else {
//            HapticFeedbackConstants.?
//        },
//        ?
//    ),
    KEY_LONG_PRESS(HapticFeedbackConstants.LONG_PRESS, true),
    KEY_REPEAT(HapticFeedbackConstants.KEYBOARD_TAP, allowCustomDuration = false),
//    GESTURE_START(
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
//            HapticFeedbackConstants.GESTURE_START
//        } else {
//            HapticFeedbackConstants.?
//        },
//        ?
//    ),
    GESTURE_MOVE(HapticFeedbackConstants.CLOCK_TICK, false),
//    GESTURE_END(
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
//            HapticFeedbackConstants.GESTURE_END
//        } else {
//            HapticFeedbackConstants.?
//        },
//        ?
//    )
}
