/*
 * Copyright (C) 2012 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.VibrationEffect;
import android.util.SparseIntArray;
import android.view.View;

import java.util.HashSet;
import java.util.Set;

import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.common.Constants;
import helium314.keyboard.latin.settings.SettingsValues;
import helium314.keyboard.latin.utils.Haptics;

/**
 * This class gathers audio feedback and haptic feedback functions.
 * <p>
 * It offers a consistent and simple interface that allows LatinIME to forget about the
 * complexity of settings and the like.
 */
public final class AudioAndHapticFeedbackManager {
    private AudioManager mAudioManager;

    // 鯨魚鍵盤 v1.0.1: keypress sounds come from the app's own AOSP key sounds
    // (Apache-2.0, res/raw/key_click*.ogg) played through a low-latency SoundPool,
    // because the system playSoundEffect() tone depends on the vendor ROM and
    // sounded bad on the user's phone. key_click_tick.ogg is a lighter alternate
    // kept spare for a future sound-scheme switch; it is not wired to a key.
    private SoundPool mSoundPool;
    private final SparseIntArray mSoundIds = new SparseIntArray();
    private final Set<Integer> mLoadedSoundIds = new HashSet<>();

    private SettingsValues mSettingsValues;
    private boolean mSoundOn;
    private boolean mDoNotDisturb;

    private static final AudioAndHapticFeedbackManager sInstance =
            new AudioAndHapticFeedbackManager();

    public static AudioAndHapticFeedbackManager getInstance() {
        return sInstance;
    }

    private AudioAndHapticFeedbackManager() {
        // Intentional empty constructor for singleton.
    }

    public static void init(final Context context) {
        sInstance.initInternal(context);
    }

    private void initInternal(final Context context) {
        mAudioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        // M3E: all vibration goes through the single Haptics entry from here on
        Haptics.INSTANCE.init(context);
        initSoundPool(context.getApplicationContext());
    }

    private void initSoundPool(final Context context) {
        if (mSoundPool != null) {
            return;
        }
        final AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        mSoundPool = new SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(attributes)
                .build();
        mSoundPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
            if (status == 0) {
                mLoadedSoundIds.add(sampleId);
            }
        });
        loadSound(context, R.raw.key_click);
        loadSound(context, R.raw.key_click_space);
        loadSound(context, R.raw.key_click_delete);
        loadSound(context, R.raw.key_click_return);
    }

    private void loadSound(final Context context, final int resId) {
        final int soundId = mSoundPool.load(context, resId, 1);
        mSoundIds.put(resId, soundId);
    }

    /**
     * v1.0.2 opt: release the SoundPool (native mixer + loaded samples) when the
     * IME is destroyed, so it is not held while the keyboard is inactive. The
     * pool is rebuilt lazily: init() on the next IME start, or
     * playKeyClickPreview() from the settings screen. The id tables are cleared
     * too — a stale sample id from the released pool must never be mistaken for
     * a loaded sound after a rebuild.
     */
    public void releaseSoundPool() {
        if (mSoundPool != null) {
            mSoundPool.release();
            mSoundPool = null;
        }
        mSoundIds.clear();
        mLoadedSoundIds.clear();
    }

    /** Keypress volume as a 0..1 SoundPool gain; the -0.01 "system default" means full. */
    private float keypressVolume() {
        if (mSettingsValues == null) {
            return 1.0f;
        }
        final float volume = mSettingsValues.mKeypressSoundVolume;
        if (volume < 0) {
            return 1.0f;
        }
        return Math.min(1.0f, volume);
    }

    /** Preview for the keypress volume slider: plays the standard key sound once. */
    public void playKeyClickPreview(final Context context, final float volume) {
        // The settings screen can be opened before the IME ever started, so the
        // SoundPool may not exist yet — build it lazily here.
        if (mSoundPool == null) {
            initSoundPool(context.getApplicationContext());
        }
        final float gain = volume < 0 ? 1.0f : Math.min(1.0f, volume);
        if (!playBundledSound(R.raw.key_click, gain)) {
            if (mAudioManager != null) {
                mAudioManager.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, gain);
            }
        }
    }

    /** Play one of the bundled sounds; returns false when it is not loaded (yet). */
    private boolean playBundledSound(final int resId, final float volume) {
        if (mSoundPool == null) {
            return false;
        }
        final int soundId = mSoundIds.get(resId, 0);
        if (soundId == 0 || !mLoadedSoundIds.contains(soundId)) {
            return false;
        }
        return mSoundPool.play(soundId, volume, volume, 1, 0, 1.0f) != 0;
    }

    public void performHapticAndAudioFeedback(
        final int code,
        final View viewToPerformHapticFeedbackOn,
        final HapticEvent hapticEvent
    ) {
        performHapticFeedback(viewToPerformHapticFeedbackOn, hapticEvent);
        performAudioFeedback(code, hapticEvent);
    }

    public boolean hasVibrator() {
        return Haptics.INSTANCE.getHasVibrator();
    }

    public void vibrate(final long milliseconds) {
        Haptics.INSTANCE.oneShot(milliseconds, VibrationEffect.DEFAULT_AMPLITUDE);
    }

    private boolean reevaluateIfSoundIsOn() {
        if (mSettingsValues == null || !mSettingsValues.mSoundOn || mAudioManager == null || mDoNotDisturb) {
            return false;
        }
        return mAudioManager.getRingerMode() == AudioManager.RINGER_MODE_NORMAL;
    }

    public void performAudioFeedback(final int code, final HapticEvent hapticEvent) {
        // if mAudioManager is null, we can't play a sound anyway, so return
        if (mAudioManager == null) {
            return;
        }
        if (!mSoundOn) {
            return;
        }
        // KEY_TOGGLE (Shift) keeps the normal key-click sound; only its vibration differs.
        if (hapticEvent != HapticEvent.KEY_PRESS && hapticEvent != HapticEvent.KEY_TOGGLE) {
            return;
        }
        final int soundRes = switch (code) {
            case KeyCode.DELETE -> R.raw.key_click_delete;
            case Constants.CODE_ENTER -> R.raw.key_click_return;
            case Constants.CODE_SPACE -> R.raw.key_click_space;
            default -> R.raw.key_click;
        };
        if (playBundledSound(soundRes, keypressVolume())) {
            return;
        }
        // Fallback: bundled sound not loaded (yet) — use the system tone so a
        // keypress is never silent when sound is on.
        final int sound = switch (code) {
            case KeyCode.DELETE -> AudioManager.FX_KEYPRESS_DELETE;
            case Constants.CODE_ENTER -> AudioManager.FX_KEYPRESS_RETURN;
            case Constants.CODE_SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR;
            default -> AudioManager.FX_KEYPRESS_STANDARD;
        };
        mAudioManager.playSoundEffect(sound, mSettingsValues.mKeypressSoundVolume);
    }

    public void performHapticFeedback(final View viewToPerformHapticFeedbackOn, final HapticEvent hapticEvent) {
        if (!mSettingsValues.mVibrateOn || (mDoNotDisturb && !mSettingsValues.mVibrateInDndMode)) {
            return;
        }
        if (hapticEvent == HapticEvent.NO_HAPTICS) {
            // Avoid surprises with the handling of HapticFeedbackConstants.NO_HAPTICS
            return;
        }
        if (hapticEvent.allowCustomDuration && mSettingsValues.mKeypressVibrationDuration >= 0) {
            vibrate(mSettingsValues.mKeypressVibrationDuration);
            return;
        }
        // M3E: predefined effects through the single Haptics entry
        // (the view is no longer used for vibration; kept in the signature for callers)
        if (hapticEvent == HapticEvent.KEY_LONG_PRESS) {
            Haptics.INSTANCE.heavyClick();
        } else if (hapticEvent == HapticEvent.GESTURE_MOVE || hapticEvent == HapticEvent.KEY_TOGGLE) {
            Haptics.INSTANCE.tick();
        } else {
            Haptics.INSTANCE.click();
        }
    }

    public void onSettingsChanged(final SettingsValues settingsValues) {
        mSettingsValues = settingsValues;
        mSoundOn = reevaluateIfSoundIsOn();
    }

    public void onRingerModeChanged(boolean doNotDisturb) {
        mDoNotDisturb = doNotDisturb;
        Haptics.INSTANCE.setDoNotDisturb(doNotDisturb);
        mSoundOn = reevaluateIfSoundIsOn();
    }
}
