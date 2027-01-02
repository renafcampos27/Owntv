package tv.own.owntv.di

import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import tv.own.owntv.player.LivePreviewEngine
import tv.own.owntv.player.OwnTVPlayer

/** App-wide libmpv player. */
val playerModule = module {
    single {
        val context = androidContext()
        tv.own.owntv.player.PlaybackMemoryMonitor(context, get(), get()) {
            coil3.SingletonImageLoader.get(context).memoryCache?.clear()
        }
    }
    // Tails own-process logcat for MediaCodec/AudioTrack errors the engines can't expose.
    single { tv.own.owntv.player.PlayerDiagnostics() }
    // Named, because nine consecutive get() calls silently depend on parameter ORDER: reorder the
    // constructor and Koin still resolves by type, so two same-typed dependencies would swap unnoticed.
    single {
        OwnTVPlayer(
            context = androidContext(),
            settings = get(),
            connectivity = get(),
            streamingHttp = get(), // ExoPlayer image-sub handoff
            diagnostics = get(),
            proxyHolder = get(),
            vodEngineStore = get(),
            localeStore = get(),
            playbackPrefs = get(), // per-item zoom and audio timing
            recordingManager = get(), // reopen a released local recording on foreground return
        )
    }
    // ExoPlayer engine for the fast Live preview pane (mpv stays the full/fullscreen player).
    // context, streamingHttp, diagnostics, settings, connectivity (auto-resume when the network
    // returns), playbackPrefs (per-channel zoom/volume)
    single { LivePreviewEngine(androidContext(), get(), get(), get(), get(), get()) }
    // Android TV audio-focus policy for all supported boxes.
    single {
        val context = androidContext()

        tv.own.owntv.player.PlaybackSession(context,
            pauseWhenOutputDisconnects = false)
    }
    // Bridges the playing item to the OpenSubtitles search. Bound here rather than with the rest of
    // the subtitle stack because it takes the player; it follows the engine to :player-core.
    single { tv.own.owntv.core.subtitles.SubtitleController(get(), get(), get(), get()) }
}
