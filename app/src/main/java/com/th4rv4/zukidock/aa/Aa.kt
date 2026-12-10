package com.th4rv4.zukidock.aa

/** Android Auto protocol numbers this app uses. */
object Aa {
    const val PORT = 5277

    /** We ask for 1.7; every Android Auto version answers it. */
    const val VERSION_MAJOR = 1
    const val VERSION_MINOR = 7

    // Channels. The phone opens the ones we announce in service discovery.
    const val CH_CONTROL = 0
    const val CH_SENSOR = 1
    const val CH_VIDEO = 2
    const val CH_INPUT = 3
    const val CH_SYSTEM_AUDIO = 5
    const val CH_MIC = 7
    const val CH_MEDIA_STATUS = 9

    // Frame flags: independent bits.
    const val FLAG_FIRST = 0x01
    const val FLAG_LAST = 0x02
    const val FLAG_CONTROL = 0x04
    const val FLAG_ENCRYPTED = 0x08

    // Control messages (any channel, sent with FLAG_CONTROL off channel 0).
    const val VERSION_REQUEST = 1
    const val VERSION_RESPONSE = 2
    const val SSL_HANDSHAKE = 3
    const val AUTH_COMPLETE = 4
    const val SERVICE_DISCOVERY_REQUEST = 5
    const val SERVICE_DISCOVERY_RESPONSE = 6
    const val CHANNEL_OPEN_REQUEST = 7
    const val CHANNEL_OPEN_RESPONSE = 8
    const val CHANNEL_CLOSE = 9
    const val PING_REQUEST = 11
    const val PING_RESPONSE = 12
    const val NAV_FOCUS_REQUEST = 13
    const val NAV_FOCUS_NOTIFICATION = 14
    const val BYEBYE_REQUEST = 15
    const val BYEBYE_RESPONSE = 16
    const val VOICE_SESSION = 17
    const val AUDIO_FOCUS_REQUEST = 18
    const val AUDIO_FOCUS_NOTIFICATION = 19

    fun isControlType(type: Int) = type in 1..26

    // Media channel messages (video, audio, mic).
    const val MEDIA_DATA = 0x0000
    const val MEDIA_CODEC_CONFIG = 0x0001
    const val MEDIA_SETUP = 0x8000
    const val MEDIA_START = 0x8001
    const val MEDIA_STOP = 0x8002
    const val MEDIA_CONFIG = 0x8003
    const val MEDIA_ACK = 0x8004
    const val MIC_REQUEST = 0x8005
    const val MIC_RESPONSE = 0x8006
    const val VIDEO_FOCUS_REQUEST = 0x8007
    const val VIDEO_FOCUS_NOTIFICATION = 0x8008

    // Sensor channel.
    const val SENSOR_REQUEST = 0x8001
    const val SENSOR_RESPONSE = 0x8002
    const val SENSOR_BATCH = 0x8003

    // Input channel.
    const val INPUT_REPORT = 0x8001
    const val KEY_BINDING_REQUEST = 0x8002
    const val KEY_BINDING_RESPONSE = 0x8003

    // Media status channel: what is playing on the phone.
    const val MEDIA_STATUS = 0x8001
    const val MEDIA_METADATA = 0x8003

    // Media keys, as Android keycodes.
    const val KEY_PLAY_PAUSE = 85
    const val KEY_NEXT = 87
    const val KEY_PREVIOUS = 88
    const val KEY_PLAY = 126
    const val KEY_PAUSE = 127

    // Sensor types.
    const val SENSOR_NIGHT = 10
    const val SENSOR_DRIVING_STATUS = 13

    // Codecs and streams.
    const val CODEC_AUDIO_PCM = 1
    const val CODEC_VIDEO_H264 = 3
    const val STREAM_SYSTEM = 2

    // Video focus modes.
    const val FOCUS_PROJECTED = 1
    const val FOCUS_NATIVE = 2

    const val VEHICLE_TYPE_CAR = 1

    fun channelName(ch: Int) = when (ch) {
        CH_CONTROL -> "control"
        CH_SENSOR -> "sensor"
        CH_VIDEO -> "video"
        CH_INPUT -> "input"
        CH_SYSTEM_AUDIO -> "system-audio"
        CH_MIC -> "mic"
        CH_MEDIA_STATUS -> "media-status"
        else -> "ch$ch"
    }
}
