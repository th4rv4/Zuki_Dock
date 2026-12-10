package com.th4rv4.zukidock.aa

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.th4rv4.zukidock.Log
import com.th4rv4.zukidock.PhoneNetwork
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * One Android Auto session with the phone's head unit server: connect, agree a version, TLS,
 * service discovery, then answer the phone until one side ends it.
 *
 * Runs on its own thread (reading) plus a send thread, so nothing here ever blocks the UI.
 */
class Session(
    private val context: Context,
    private val phoneIp: String,
    private val geometry: Geometry,
    private val listener: Listener,
) {
    enum class Phase { CONNECTING, HANDSHAKE, RUNNING, ENDED }

    /** Why a session ended, in the words the home screen shows. */
    enum class End(val message: String) {
        USER("You disconnected."),
        PHONE("Android Auto on your phone ended the session."),
        CONNECT_FAILED("Couldn't reach your phone. Is the head unit server running?"),
        PHONE_SILENT("Your phone took the connection but Android Auto didn't answer."),
        TLS_FAILED("Android Auto refused the secure connection."),
        LINK_LOST("Lost the connection to your phone."),
        ERROR("Something went wrong talking to Android Auto."),
    }

    interface Listener {
        fun onPhase(phase: Phase)
        fun onEnded(end: End)
        /** Video has been set up by the phone; the screen can now be shown. */
        fun onVideoReady()
        /** What is playing on the phone changed. */
        fun onMedia(media: Media)
    }

    /** What is playing on the phone, merged from the phone's status and track updates. */
    data class Media(
        /** 1 stopped, 2 playing, 3 paused; 0 until the phone says. */
        val state: Int = 0,
        val source: String? = null,
        val positionSeconds: Int = 0,
        val song: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val art: ByteArray? = null,
        val durationSeconds: Int = 0,
    ) {
        val playing get() = state == 2
        /** Something is loaded, playing or paused. */
        val active get() = (state == 2 || state == 3) && !song.isNullOrEmpty()
    }

    @Volatile private var media = Media()

    /** Where decoded video goes. Null until the projection screen has a surface. */
    interface VideoSink {
        fun onCodecConfig(data: ByteArray, offset: Int, length: Int)
        fun onFrame(data: ByteArray, offset: Int, length: Int, timestampUs: Long)
    }

    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var tls: Tls? = null
    @Volatile private var stopping = false
    @Volatile private var endReported = false
    @Volatile private var userEnded = false
    @Volatile private var lastInboundMs = 0L
    @Volatile private var videoSetUp = false
    @Volatile private var videoSessionId = 0
    @Volatile private var audioSessionId = 0
    @Volatile var videoSink: VideoSink? = null
        private set
    @Volatile private var surfaceReady = false
    /** The phone's last SPS/PPS, replayed to a new decoder when the screen comes back. */
    @Volatile private var codecConfig: ByteArray? = null
    @Volatile private var replayCodecConfig = false
    @Volatile private var sendFailed: End? = null

    private val sendThread = HandlerThread("aa-send").apply { start() }
    private val sendHandler = Handler(sendThread.looper)
    private val readThread = Thread(::run, "aa-read")

    /** Partly received messages, per channel, with the flags of their first fragment. */
    private class Partial(val flags: Int, val bytes: ByteArrayOutputStream)
    private val assembly = HashMap<Int, Partial>()

    fun start() = readThread.start()

    /** Ends the session cleanly: tell the phone goodbye, then close. */
    fun stop() {
        if (userEnded || stopping) return
        userEnded = true
        Log.i("Session: stopping (you disconnected)")
        if (tls != null && out != null) {
            // ByeByeRequest: reason=1 (USER_SELECTION)
            send(Aa.CH_CONTROL, Aa.BYEBYE_REQUEST, ProtoWriter().varint(1, 1).toByteArray())
            sendHandler.postDelayed({ close() }, BYEBYE_WAIT_MS)
        } else close()
    }

    /** The projection screen gained or lost its surface. Video only flows while it is shown. */
    fun setVideoSink(sink: VideoSink?) {
        replayCodecConfig = sink != null && codecConfig != null
        videoSink = sink
        surfaceReady = sink != null
        if (videoSetUp) sendVideoFocus(surfaceReady)
    }

    /** A touch on screen, already in video coordinates. [action] is the protocol's PointerAction. */
    fun sendTouch(action: Int, actionIndex: Int, pointers: List<IntArray>) {
        // InputReport: timestamp=1 (ns), touch_event=3 { pointer_data=1 { x=1, y=2, pointer_id=3 },
        //   action_index=2, action=3 }
        val report = ProtoWriter()
            .varint(1, SystemClock.elapsedRealtimeNanos())
            .message(3) {
                for (p in pointers) message(1) {
                    varint(1, p[0]); varint(2, p[1]); varint(3, p[2])
                }
                varint(2, actionIndex)
                varint(3, action)
            }
        send(Aa.CH_INPUT, Aa.INPUT_REPORT, report.toByteArray())
    }

    /** A media key press: play/pause, next, previous. Sent as down then up. */
    fun sendKey(keycode: Int) {
        for (down in booleanArrayOf(true, false)) {
            // InputReport: timestamp=1 (ns), key_event=4 { keys=1 { keycode=1, down=2, metastate=3, longpress=4 } }
            val report = ProtoWriter()
                .varint(1, SystemClock.elapsedRealtimeNanos())
                .message(4) {
                    message(1) { varint(1, keycode); bool(2, down); varint(3, 0); bool(4, false) }
                }
            send(Aa.CH_INPUT, Aa.INPUT_REPORT, report.toByteArray())
        }
    }

    /** Tells Android Auto whether it is night, for its dark theme. */
    fun sendNight(night: Boolean) {
        // SensorBatch: night_mode=10 { is_night_mode=1 }
        send(Aa.CH_SENSOR, Aa.SENSOR_BATCH, ProtoWriter().message(10) { bool(1, night) }.toByteArray())
    }

    // ---- The session thread ----

    private fun run() {
        try {
            listener.onPhase(Phase.CONNECTING)
            connect()
            listener.onPhase(Phase.HANDSHAKE)
            negotiateVersion()
            handshake()
            listener.onPhase(Phase.RUNNING)
            readLoop()
            end(if (userEnded) End.USER else sendFailed ?: End.LINK_LOST, "closed")
        } catch (e: SessionEnd) {
            end(e.end, e.message)
        } catch (e: Exception) {
            end(if (userEnded) End.USER else sendFailed ?: End.LINK_LOST, e.toString())
        }
    }

    private fun connect() {
        Log.i("Session: connecting to $phoneIp:${Aa.PORT}")
        val s = Socket()
        socket = s
        try {
            PhoneNetwork.networkFor(context, phoneIp)?.let {
                it.bindSocket(s)
                Log.i("Session: using Wi-Fi network $it")
            }
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(phoneIp, Aa.PORT), CONNECT_TIMEOUT_MS)
        } catch (e: IOException) {
            try { s.close() } catch (_: IOException) {}
            if (userEnded) throw SessionEnd(End.USER, "stopped while connecting")
            throw SessionEnd(End.CONNECT_FAILED, e.toString())
        }
        out = s.getOutputStream()
        Log.i("Session: TCP connected")
    }

    private fun negotiateVersion() {
        // Unencrypted: channel 0, flags FIRST|LAST, length 6, type 1, major, minor.
        val v = byteArrayOf(0, 3, 0, 6, 0, Aa.VERSION_REQUEST.toByte(),
            0, Aa.VERSION_MAJOR.toByte(), 0, Aa.VERSION_MINOR.toByte())
        writeRaw(v)
        Log.i("Session: version ${Aa.VERSION_MAJOR}.${Aa.VERSION_MINOR} requested")
        val input = DataInputStream(socket!!.getInputStream())
        socket!!.soTimeout = HANDSHAKE_TIMEOUT_MS
        try {
            while (true) {
                val f = readPlainFrame(input)
                if (f.type == Aa.VERSION_RESPONSE) {
                    val p = f.payload
                    val major = u16(p, 0); val minor = u16(p, 2)
                    val status = if (p.size >= 6) u16(p, 4).toShort().toInt() else 0
                    Log.i("Session: phone answered version $major.$minor, status $status")
                    if (status == -1) throw SessionEnd(End.ERROR, "phone refused version")
                    return
                }
                Log.w("Session: ignoring message type ${f.type} before the version answer")
            }
        } catch (e: SocketTimeoutException) {
            throw SessionEnd(End.PHONE_SILENT, "no version answer in ${HANDSHAKE_TIMEOUT_MS}ms")
        }
    }

    private fun handshake() {
        val input = DataInputStream(socket!!.getInputStream())
        val t = Tls(context)
        try {
            t.handshake(
                send = { bytes -> writeRaw(plainFrame(Aa.SSL_HANDSHAKE, bytes)) },
                receive = {
                    var f = readPlainFrame(input)
                    while (f.type != Aa.SSL_HANDSHAKE) {
                        Log.w("Session: ignoring message type ${f.type} during TLS")
                        f = readPlainFrame(input)
                    }
                    f.payload
                },
            )
        } catch (e: SocketTimeoutException) {
            throw SessionEnd(End.PHONE_SILENT, "phone went quiet during TLS")
        } catch (e: IOException) {
            throw SessionEnd(End.TLS_FAILED, e.toString())
        }
        Log.i("Session: TLS done")
        // AuthComplete, still unencrypted: AuthResponse { status=1: 0 }
        writeRaw(plainFrame(Aa.AUTH_COMPLETE, byteArrayOf(0x08, 0x00)))
        tls = t
        // From here reads block; the keepalive watches for a phone that has gone quiet.
        socket!!.soTimeout = 0
        lastInboundMs = SystemClock.elapsedRealtime()
        sendHandler.postDelayed(keepalive, PING_INTERVAL_MS)
    }

    private fun readLoop() {
        val input = DataInputStream(socket!!.getInputStream())
        val header = ByteArray(4)
        while (!stopping) {
            input.readFully(header)
            lastInboundMs = SystemClock.elapsedRealtime()
            val channel = header[0].toInt() and 0xFF
            val flags = header[1].toInt() and 0xFF
            val length = u16(header, 2)
            val first = flags and Aa.FLAG_FIRST != 0
            val last = flags and Aa.FLAG_LAST != 0
            if (first && !last) input.readFully(ByteArray(4)) // total length of the whole message
            val body = ByteArray(length)
            input.readFully(body)

            val plain = if (flags and Aa.FLAG_ENCRYPTED != 0) tls!!.decrypt(body, 0, body.size) else body
            if (first && last) {
                dispatch(channel, flags, plain, plain.size)
            } else {
                val part = if (first) Partial(flags, ByteArrayOutputStream(64 * 1024)).also { assembly[channel] = it }
                    else assembly[channel]
                if (part == null) {
                    Log.w("Session: dropped a fragment on ${Aa.channelName(channel)} with no start")
                    continue
                }
                part.bytes.write(plain)
                if (last) {
                    assembly.remove(channel)
                    val whole = part.bytes.toByteArray()
                    dispatch(channel, part.flags, whole, whole.size)
                }
            }
        }
    }

    private fun dispatch(channel: Int, flags: Int, msg: ByteArray, size: Int) {
        if (size < 2) return
        val type = u16(msg, 0)
        try {
            val channelControl = flags and Aa.FLAG_CONTROL != 0 ||
                type == Aa.CHANNEL_OPEN_REQUEST || type == Aa.CHANNEL_CLOSE
            when {
                channel == Aa.CH_CONTROL -> onControl(type, msg, size)
                channelControl -> onChannelControl(channel, type, msg, size)
                else -> onChannel(channel, type, msg, size)
            }
        } catch (e: SessionEnd) {
            throw e
        } catch (e: Exception) {
            Log.e("Session: couldn't handle type $type on ${Aa.channelName(channel)}", e)
        }
    }

    private fun onControl(type: Int, msg: ByteArray, size: Int) {
        val body = ProtoReader.of(msg, 2, size - 2)
        when (type) {
            Aa.SERVICE_DISCOVERY_REQUEST -> {
                Log.i("Session: phone is ${body.string(5)} ${body.string(4)}; sending services")
                send(Aa.CH_CONTROL, Aa.SERVICE_DISCOVERY_RESPONSE, Discovery.response(geometry))
            }
            Aa.PING_REQUEST -> {
                // PingResponse { timestamp=1 } echoes the phone's.
                send(Aa.CH_CONTROL, Aa.PING_RESPONSE, ProtoWriter().varint(1, body.long(1)).toByteArray())
            }
            Aa.PING_RESPONSE -> Unit
            Aa.AUDIO_FOCUS_REQUEST -> {
                // GAIN(1)->GAIN(1), GAIN_TRANSIENT(2)->GAIN_TRANSIENT(2),
                // MAY_DUCK(3)->GAIN_TRANSIENT_GUIDANCE_ONLY(7), RELEASE(4)->LOSS(3)
                val state = when (body.int(1)) { 1 -> 1; 2 -> 2; 3 -> 7; 4 -> 3; else -> 3 }
                Log.i("Session: audio focus request ${body.int(1)} -> $state")
                send(Aa.CH_CONTROL, Aa.AUDIO_FOCUS_NOTIFICATION,
                    ProtoWriter().varint(1, state).bool(2, false).toByteArray())
            }
            Aa.NAV_FOCUS_REQUEST -> {
                // NavFocusNotification { focus_type=1: PROJECTED(2) }
                send(Aa.CH_CONTROL, Aa.NAV_FOCUS_NOTIFICATION, ProtoWriter().varint(1, 2).toByteArray())
            }
            Aa.BYEBYE_REQUEST -> {
                Log.i("Session: phone said goodbye (reason ${body.int(1)})")
                send(Aa.CH_CONTROL, Aa.BYEBYE_RESPONSE, ByteArray(0))
                sendHandler.postDelayed({ close() }, 300)
                throw SessionEnd(End.PHONE, "byebye")
            }
            Aa.BYEBYE_RESPONSE -> {
                Log.i("Session: phone confirmed goodbye")
                throw SessionEnd(End.USER, "byebye response")
            }
            Aa.VOICE_SESSION -> Log.i("Session: voice session ${if (body.int(1) == 1) "started" else "stopped"}")
            else -> Log.i("Session: control message $type (${size - 2} bytes) not handled")
        }
    }

    /** Control messages that arrive on a service channel: opening it. */
    private fun onChannelControl(channel: Int, type: Int, msg: ByteArray, size: Int) {
        when (type) {
            Aa.CHANNEL_OPEN_REQUEST -> {
                Log.i("Session: phone opened ${Aa.channelName(channel)}")
                // ChannelOpenResponse { status=1: SUCCESS(0) }
                send(channel, Aa.CHANNEL_OPEN_RESPONSE, ProtoWriter().varint(1, 0).toByteArray())
            }
            Aa.CHANNEL_CLOSE -> Log.i("Session: phone closed ${Aa.channelName(channel)}")
            else -> Log.i("Session: control message $type on ${Aa.channelName(channel)} not handled")
        }
    }

    private fun onChannel(channel: Int, type: Int, msg: ByteArray, size: Int) {
        when (channel) {
            Aa.CH_VIDEO -> onVideo(type, msg, size)
            Aa.CH_SYSTEM_AUDIO -> onSystemAudio(type, msg, size)
            Aa.CH_SENSOR -> onSensor(type, msg, size)
            Aa.CH_INPUT -> onInput(type, msg, size)
            Aa.CH_MIC -> onMic(type, msg, size)
            Aa.CH_MEDIA_STATUS -> onMediaStatus(type, msg, size)
            else -> Log.i("Session: type $type on ${Aa.channelName(channel)} not handled")
        }
    }

    private fun onVideo(type: Int, msg: ByteArray, size: Int) {
        when (type) {
            Aa.MEDIA_DATA -> {
                val sink = videoSink
                if (sink != null && replayCodecConfig) {
                    replayCodecConfig = false
                    codecConfig?.let { sink.onCodecConfig(it, 0, it.size) }
                }
                // Type, then an 8-byte timestamp in microseconds, then H.264.
                if (size > 10) sink?.onFrame(msg, 10, size - 10, u64(msg, 2))
                ackVideo()
            }
            Aa.MEDIA_CODEC_CONFIG -> {
                codecConfig = msg.copyOfRange(2, size)
                replayCodecConfig = false
                videoSink?.onCodecConfig(msg, 2, size - 2)
            }
            Aa.MEDIA_SETUP -> {
                Log.i("Session: video setup, codec ${ProtoReader.of(msg, 2, size - 2).int(1)}")
                sendConfig(Aa.CH_VIDEO, VIDEO_MAX_UNACKED)
                videoSetUp = true
                listener.onVideoReady()
                if (surfaceReady) sendVideoFocus(true)
            }
            Aa.MEDIA_START -> {
                val start = ProtoReader.of(msg, 2, size - 2)
                videoSessionId = start.int(1)
                Log.i("Session: video started, session $videoSessionId, config ${start.int(2)}")
            }
            Aa.MEDIA_STOP -> Log.i("Session: video stopped")
            Aa.VIDEO_FOCUS_REQUEST -> {
                val mode = ProtoReader.of(msg, 2, size - 2).int(2)
                Log.i("Session: phone asked for video focus mode $mode")
                if (mode == Aa.FOCUS_PROJECTED) sendVideoFocus(surfaceReady)
            }
            else -> Log.i("Session: video message $type not handled")
        }
    }

    private fun onSystemAudio(type: Int, msg: ByteArray, size: Int) {
        when (type) {
            // System sounds are acknowledged and dropped: sound stays on the phone.
            Aa.MEDIA_DATA -> send(Aa.CH_SYSTEM_AUDIO, Aa.MEDIA_ACK, ack(audioSessionId))
            Aa.MEDIA_CODEC_CONFIG -> Unit
            Aa.MEDIA_SETUP -> {
                sendConfig(Aa.CH_SYSTEM_AUDIO, AUDIO_MAX_UNACKED)
                // AudioFocusNotification { focus_state=1: GAIN, unsolicited=2: true }
                send(Aa.CH_CONTROL, Aa.AUDIO_FOCUS_NOTIFICATION, ProtoWriter().varint(1, 1).bool(2, true).toByteArray())
            }
            Aa.MEDIA_START -> audioSessionId = ProtoReader.of(msg, 2, size - 2).int(1)
            Aa.MEDIA_STOP -> Unit
            else -> Log.i("Session: system audio message $type not handled")
        }
    }

    private fun onMediaStatus(type: Int, msg: ByteArray, size: Int) {
        val body = ProtoReader.of(msg, 2, size - 2)
        val old = media
        media = when (type) {
            // MediaPlaybackStatus: state=1, media_source=2, playback_seconds=3. Any field may be
            // missing from an update, so keep what we had.
            Aa.MEDIA_STATUS -> old.copy(
                state = if (body.has(1)) body.int(1) else old.state,
                source = body.string(2) ?: old.source,
                positionSeconds = if (body.has(3)) body.int(3) else old.positionSeconds,
            )
            // MediaMetaData: song=1, artist=2, album=3, album_art=4, duration_seconds=6
            Aa.MEDIA_METADATA -> {
                val song = body.string(1)
                if (song != old.song) Log.i("Session: now playing \"$song\" by ${body.string(2)}")
                old.copy(
                    song = song,
                    artist = body.string(2),
                    album = body.string(3),
                    art = body.blobs[4]?.lastOrNull() ?: if (song == old.song) old.art else null,
                    durationSeconds = body.int(6),
                )
            }
            else -> {
                Log.i("Session: media status message $type not handled")
                return
            }
        }
        if (media.state != old.state) Log.i("Session: music ${when (media.state) { 2 -> "playing"; 3 -> "paused"; 1 -> "stopped"; else -> "state ${media.state}" }}")
        listener.onMedia(media)
    }

    private fun onSensor(type: Int, msg: ByteArray, size: Int) {
        if (type != Aa.SENSOR_REQUEST) {
            Log.i("Session: sensor message $type not handled")
            return
        }
        val sensor = ProtoReader.of(msg, 2, size - 2).int(1)
        Log.i("Session: phone wants sensor $sensor")
        // SensorResponse { status=1: SUCCESS }
        send(Aa.CH_SENSOR, Aa.SENSOR_RESPONSE, ProtoWriter().varint(1, 0).toByteArray())
        when (sensor) {
            // SensorBatch: driving_status=13 { status=1: UNRESTRICTED(0) }
            Aa.SENSOR_DRIVING_STATUS ->
                send(Aa.CH_SENSOR, Aa.SENSOR_BATCH, ProtoWriter().message(13) { varint(1, 0) }.toByteArray())
            Aa.SENSOR_NIGHT -> sendNight(listenerNight())
        }
    }

    private fun onInput(type: Int, msg: ByteArray, size: Int) {
        if (type == Aa.KEY_BINDING_REQUEST) {
            // BindingResponse { status=1: SUCCESS }
            send(Aa.CH_INPUT, Aa.KEY_BINDING_RESPONSE, ProtoWriter().varint(1, 0).toByteArray())
        } else Log.i("Session: input message $type not handled")
    }

    private fun onMic(type: Int, msg: ByteArray, size: Int) {
        when (type) {
            Aa.MEDIA_SETUP -> sendConfig(Aa.CH_MIC, 1)
            Aa.MIC_REQUEST -> {
                val open = ProtoReader.of(msg, 2, size - 2).bool(1)
                Log.i("Session: phone asked to ${if (open) "open" else "close"} the mic; this dock doesn't record")
                // MicrophoneResponse { status=1, session_id=2 }
                send(Aa.CH_MIC, Aa.MIC_RESPONSE, ProtoWriter().varint(1, 0).varint(2, 0).toByteArray())
            }
            Aa.MEDIA_ACK -> Unit
            else -> Log.i("Session: mic message $type not handled")
        }
    }

    /** Night or day, as this phone's own night mode says. */
    private fun listenerNight(): Boolean {
        val mode = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    // ---- Sending ----

    private fun sendConfig(channel: Int, maxUnacked: Int) {
        // Config { status=1: READY(2), max_unacked=2, configuration_indices=3: [0] }
        send(channel, Aa.MEDIA_CONFIG, ProtoWriter().varint(1, 2).varint(2, maxUnacked).varint(3, 0).toByteArray())
    }

    private fun sendVideoFocus(projected: Boolean) {
        Log.i("Session: video focus ${if (projected) "on this screen" else "released"}")
        // VideoFocusNotification { mode=1, unsolicited=2 }
        send(Aa.CH_VIDEO, Aa.VIDEO_FOCUS_NOTIFICATION,
            ProtoWriter().varint(1, if (projected) Aa.FOCUS_PROJECTED else Aa.FOCUS_NATIVE).bool(2, true).toByteArray())
    }

    private fun ackVideo() = send(Aa.CH_VIDEO, Aa.MEDIA_ACK, ack(videoSessionId))

    /** Ack { session_id=1, ack=2: 1 } */
    private fun ack(session: Int) = ProtoWriter().varint(1, session).varint(2, 1).toByteArray()

    /** Queues an encrypted message for the phone. Safe from any thread. */
    private fun send(channel: Int, type: Int, payload: ByteArray) {
        sendHandler.post {
            val t = tls ?: return@post
            try {
                val plain = ByteArray(2 + payload.size)
                plain[0] = (type shr 8).toByte()
                plain[1] = type.toByte()
                payload.copyInto(plain, 2)
                val enc = t.encrypt(plain)
                var flags = Aa.FLAG_FIRST or Aa.FLAG_LAST or Aa.FLAG_ENCRYPTED
                if (channel != Aa.CH_CONTROL && Aa.isControlType(type)) flags = flags or Aa.FLAG_CONTROL
                val frame = ByteArray(4 + enc.size)
                frame[0] = channel.toByte()
                frame[1] = flags.toByte()
                frame[2] = (enc.size shr 8).toByte()
                frame[3] = enc.size.toByte()
                enc.copyInto(frame, 4)
                writeRaw(frame)
            } catch (e: IOException) {
                Log.w("Session: send failed: $e")
                sendFailed = End.LINK_LOST
                close()
            }
        }
    }

    private val keepalive = object : Runnable {
        override fun run() {
            if (stopping) return
            if (SystemClock.elapsedRealtime() - lastInboundMs > LINK_TIMEOUT_MS) {
                Log.w("Session: nothing from the phone for ${LINK_TIMEOUT_MS}ms")
                sendFailed = End.LINK_LOST
                close()
                return
            }
            // PingRequest { timestamp=1 (ns) }
            send(Aa.CH_CONTROL, Aa.PING_REQUEST, ProtoWriter().varint(1, SystemClock.elapsedRealtimeNanos()).toByteArray())
            sendHandler.postDelayed(this, PING_INTERVAL_MS)
        }
    }

    private fun writeRaw(bytes: ByteArray) {
        val o = out ?: throw IOException("not connected")
        synchronized(o) {
            o.write(bytes)
            o.flush()
        }
    }

    private fun plainFrame(type: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0, 3, (len shr 8).toByte(), len.toByte(), (type shr 8).toByte(), type.toByte()) + payload
    }

    private class Frame(val type: Int, val payload: ByteArray)

    /** Reads one unencrypted handshake message on channel 0. */
    private fun readPlainFrame(input: DataInputStream): Frame {
        val header = ByteArray(4)
        input.readFully(header)
        val length = u16(header, 2)
        if (length < 2) throw SessionEnd(End.ERROR, "bad frame length $length")
        val body = ByteArray(length)
        input.readFully(body)
        return Frame(u16(body, 0), body.copyOfRange(2, body.size))
    }

    private fun close() {
        stopping = true
        sendHandler.removeCallbacks(keepalive)
        closeSocket()
    }

    private fun closeSocket() {
        try { socket?.close() } catch (_: IOException) {}
    }

    private fun end(end: End, detail: String?) {
        // Let anything already queued (a goodbye) go out before the socket closes.
        stopping = true
        sendHandler.removeCallbacks(keepalive)
        if (!sendHandler.post { closeSocket() }) closeSocket()
        sendThread.quitSafely()
        if (endReported) return
        endReported = true
        Log.i("Session: ended: ${end.name} ($detail)")
        listener.onPhase(Phase.ENDED)
        listener.onEnded(end)
    }

    private class SessionEnd(val end: End, message: String) : Exception(message)

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 8_000
        private const val LINK_TIMEOUT_MS = 10_000L
        private const val PING_INTERVAL_MS = 1_500L
        private const val BYEBYE_WAIT_MS = 1_000L
        private const val VIDEO_MAX_UNACKED = 10
        private const val AUDIO_MAX_UNACKED = 16

        private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

        private fun u64(b: ByteArray, i: Int): Long {
            var v = 0L
            for (k in 0 until 8) v = (v shl 8) or (b[i + k].toLong() and 0xFF)
            return v
        }
    }
}
