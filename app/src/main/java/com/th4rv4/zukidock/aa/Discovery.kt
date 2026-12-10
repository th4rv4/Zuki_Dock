package com.th4rv4.zukidock.aa

/**
 * What this head unit tells the phone it has: a touch screen showing H.264 video, a sensor
 * source for night mode and driving status, system sounds, a microphone, media keys and a
 * media status feed (what is playing on the phone, for the dock's own music card).
 *
 * Android Auto ends the session with "No audio/mic" unless at least one audio sink is announced
 * (system sounds, 16 kHz mono PCM) and, for a car, a microphone. Media and speech audio are not
 * announced, so music, navigation voice and calls stay on the phone.
 */
object Discovery {

    fun response(g: Geometry): ByteArray = ProtoWriter().apply {
        // Service: id=1, sensor_source_service=2 { sensors=1 { type=1 } }
        message(1) {
            varint(1, Aa.CH_SENSOR)
            message(2) {
                message(1) { varint(1, Aa.SENSOR_DRIVING_STATUS) }
                message(1) { varint(1, Aa.SENSOR_NIGHT) }
            }
        }
        // Service: id=1, media_sink_service=3 { available_type=1, audio_type=2,
        //   video_configs=4 { codec_resolution=1, frame_rate=2 (1 = 60 fps), margin_width=3,
        //   margin_height=4, density=5, video_codec_type=10 }, available_while_in_call=5 }
        message(1) {
            varint(1, Aa.CH_VIDEO)
            message(3) {
                varint(1, Aa.CODEC_VIDEO_H264)
                varint(2, 0)
                message(4) {
                    varint(1, Geometry.RES_1920x1080)
                    varint(2, 1)
                    varint(3, g.marginWidth)
                    varint(4, g.marginHeight)
                    varint(5, g.density)
                    varint(10, Aa.CODEC_VIDEO_H264)
                }
                bool(5, true)
            }
        }
        // Service: id=1, input_source_service=4 { keycodes_supported=1, touchscreen=2 { width=1, height=2 } }
        message(1) {
            varint(1, Aa.CH_INPUT)
            message(4) {
                for (key in intArrayOf(Aa.KEY_PLAY_PAUSE, Aa.KEY_NEXT, Aa.KEY_PREVIOUS, Aa.KEY_PLAY, Aa.KEY_PAUSE)) {
                    varint(1, key)
                }
                // Touches are in Android Auto's content area, without the cropped margins.
                message(2) {
                    varint(1, g.contentWidth)
                    varint(2, g.contentHeight)
                }
            }
        }
        // Service: id=1, media_sink_service=3 { available_type=1 (PCM), audio_type=2 (SYSTEM),
        //   audio_configs=3 { sample_rate=1, number_of_bits=2, number_of_channels=3 } }
        message(1) {
            varint(1, Aa.CH_SYSTEM_AUDIO)
            message(3) {
                varint(1, Aa.CODEC_AUDIO_PCM)
                varint(2, Aa.STREAM_SYSTEM)
                message(3) {
                    varint(1, 16000)
                    varint(2, 16)
                    varint(3, 1)
                }
            }
        }
        // Service: id=1, media_source_service=5 { type=1 (PCM), audio_config=2 { 16 kHz, 16 bit, mono } }
        message(1) {
            varint(1, Aa.CH_MIC)
            message(5) {
                varint(1, Aa.CODEC_AUDIO_PCM)
                message(2) {
                    varint(1, 16000)
                    varint(2, 16)
                    varint(3, 1)
                }
            }
        }
        // Service: id=1, media_playback_service=9 {} : the phone sends what is playing.
        message(1) {
            varint(1, Aa.CH_MEDIA_STATUS)
            message(9) {}
        }
        // ServiceDiscoveryResponse: make=2, model=3, year=4, vehicle_id=5, driver_position=6,
        // head_unit_make=7, head_unit_model=8, sw_build=9, sw_version=10,
        // can_play_native_media_during_vr=11, display_name=14
        string(2, MAKE)
        string(3, MODEL)
        string(4, YEAR)
        string(5, VEHICLE_ID)
        varint(6, 0)
        string(7, HU_MAKE)
        string(8, HU_MODEL)
        string(9, "1")
        string(10, VERSION)
        bool(11, false)
        string(14, DISPLAY_NAME)
        // headunit_info=17 { make=1, model=2, year=3, vehicle_id=4, head_unit_make=5,
        //   head_unit_model=6, sw_build=7, sw_version=8, vehicle_type=9 }
        message(17) {
            string(1, MAKE)
            string(2, MODEL)
            string(3, YEAR)
            string(4, VEHICLE_ID)
            string(5, HU_MAKE)
            string(6, HU_MODEL)
            string(7, "1")
            string(8, VERSION)
            // Car, so Maps gives car routes instead of two-wheeler ones.
            varint(9, Aa.VEHICLE_TYPE_CAR)
        }
    }.toByteArray()

    private const val MAKE = "Zuki"
    private const val MODEL = "Dock"
    private const val YEAR = "2026"
    private const val VEHICLE_ID = "zukidock-car-1"
    private const val HU_MAKE = "th4rv4"
    private const val HU_MODEL = "Zuki Dock"
    private const val VERSION = "0.1.0"
    private const val DISPLAY_NAME = "Zuki Dock"
}
