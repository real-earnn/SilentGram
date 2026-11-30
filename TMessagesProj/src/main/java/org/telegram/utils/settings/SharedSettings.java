package org.telegram.utils.settings;

import org.telegram.messenger.BuildConfig;
import org.telegram.ui.ActionBar.SimpleActionBarDoneButton;
import org.telegram.utils.recorder.round.RoundVideoSession;
import org.telegram.utils.recorder.audio.AudioRecordingSession;

public final class SharedSettings {

    public static final BooleanSetting experimentalSettingsAllowed =
        BooleanSetting.of("experimental_settings_allowed", BuildConfig.DEBUG_VERSION);

    public static final BooleanSetting audioRecorderV2Enabled =
        BooleanSetting.of("audio_recorder_v2_enabled", BuildConfig.DEBUG_VERSION);

    public static final EnumSetting<AudioRecordingSession.NoiseSuppression> audioRecorderNoiseSuppression =
        EnumSetting.of("audio_recorder_noise_suppression", AudioRecordingSession.NoiseSuppression.DISABLED);

    public static final BooleanSetting roundVideoCamera2Enabled =
        BooleanSetting.of("round_video_camera2_enabled", BuildConfig.DEBUG_VERSION);

    public static final EnumSetting<RoundVideoSession.OutputResolution> roundVideoOutputResolution =
        EnumSetting.of("round_video_output_resolution", RoundVideoSession.OutputResolution.P480);

    public static final EnumSetting<RoundVideoSession.CameraResolution> roundVideoCameraResolution =
        EnumSetting.of("round_video_camera_resolution", RoundVideoSession.CameraResolution.HIGH);

    public static final EnumSetting<RoundVideoSession.FrameRate> roundVideoFrameRate =
        EnumSetting.of("round_video_frame_rate", RoundVideoSession.FrameRate.FPS_30);

    public static final IntSetting roundVideoVideoBitrate =
        IntSetting.of("round_video_video_bitrate", 1_200_000);

    public static final BooleanSetting roundVideoComposition =
        BooleanSetting.of("round_video_composition", true);

    public static final BooleanSetting silentPushEnabled =
        BooleanSetting.of("silent_push_enabled", true);

    /** SilentGram: Ghost Mode — blocks read receipts, typing status, and online status while browsing. */
    public static final BooleanSetting silentGhostMode =
        BooleanSetting.of("silent_ghost_mode", false);

    /** SilentGram: Confirm Before Call — prompts Call / Cancel before initiating voice or video calls. */
    public static final BooleanSetting silentConfirmCall =
        BooleanSetting.of("silent_confirm_call", false);

    /** SilentGram: Download Boost level (0 = Normal, 1 = Fast, 2 = Extreme). */
    public static final IntSetting silentDownloadBoost =
        IntSetting.of("silent_download_boost", 0);

    /** SilentGram: Video Player swipe gestures (left = brightness, right = volume). */
    public static final BooleanSetting silentVideoGestures =
        BooleanSetting.of("silent_video_gestures", true);

    /** SilentGram: Hybrid Voice-to-Text — use Telegram on-device tinyasr offline when supported, else SilentGram fallback. */
    public static final BooleanSetting silentHybridVoiceToText =
        BooleanSetting.of("silent_hybrid_voice_to_text", true);

    /** SilentGram: floating window geometry (dp), persisted across sessions. 0 = default. */
    public static final IntSetting silentFloatingWidthDp =
        IntSetting.of("silent_floating_width_dp", 0);
    public static final IntSetting silentFloatingXDp =
        IntSetting.of("silent_floating_x_dp", 0);
    public static final IntSetting silentFloatingYDp =
        IntSetting.of("silent_floating_y_dp", 0);

    public static final EnumSetting<RoundVideoSession.CameraFacing> roundVideoLastCamera =
        EnumSetting.of("round_video_last_camera", RoundVideoSession.CameraFacing.FRONT);

    public static final EnumSetting<SimpleActionBarDoneButton.Style> headerDoneButtonStyle =
        EnumSetting.of("header_done_button_style", SimpleActionBarDoneButton.Style.GLASS);

    public static final EnumSetting<SimpleActionBarDoneButton.Shape> headerDoneButtonShape =
        EnumSetting.of("header_done_button_shape", SimpleActionBarDoneButton.Shape.TEXT);

    private SharedSettings() {
    }
}
