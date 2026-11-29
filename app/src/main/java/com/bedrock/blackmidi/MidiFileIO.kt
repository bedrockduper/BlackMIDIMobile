package com.bedrock.blackmidi

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

data class TempoEvent(
    var tick: Long,
    var bpm: Float
)

data class SustainEvent(
    var tick: Long,
    var isDown: Boolean,
    var channel: Int = 0
)

data class ImportedMidiData(
    val notes: List<MidiNote>,
    val tempoEvents: List<TempoEvent>,
    val sustainEvents: List<SustainEvent>,
    val hasChannel10: Boolean
)

object MidiFileIO {

    private const val TICKS_PER_QUARTER = 480

    private data class RawMidiEvent(
        val tick: Long,
        val bytes: ByteArray
    )

    fun exportMidi(
        outputStream: OutputStream,
        notes: List<MidiNote>,
        tempoEvents: List<TempoEvent>,
        sustainEvents: List<SustainEvent>,
        includeChannel10: Boolean
    ) {
        val validNotes = notes.filter { includeChannel10 || it.channel != 9 }
        val notesByChannel = validNotes.groupBy { it.channel.coerceIn(0, 15) }
        val sustainByChannel = sustainEvents
            .filter { includeChannel10 || it.channel != 9 }
            .groupBy { it.channel.coerceIn(0, 15) }

        val activeChannels = (notesByChannel.keys + sustainByChannel.keys).sorted()
        val trackCount = 1 + activeChannels.size
        val out = DataOutputStream(outputStream.buffered())

        out.writeBytes("MThd")
        out.writeInt(6)
        out.writeShort(1)
        out.writeShort(trackCount)
        out.writeShort(TICKS_PER_QUARTER)

        // Track 0: Mid-Song Tempo Automation Track (0xFF 0x51)
        val sortedTempos = tempoEvents.sortedBy { it.tick }.ifEmpty {
            listOf(TempoEvent(0L, 120f))
        }
        val tempoTrack = ByteArrayOutputStream()
        var lastTempoTick = 0L
        for (i in 0 until sortedTempos.size) {
            val te = sortedTempos[i]
            val delta = (te.tick - lastTempoTick).coerceAtLeast(0L)
            lastTempoTick = te.tick
            val safeBpm = te.bpm.coerceIn(10f, 999f)
            val microsPerQuarter = (60_000_000.0 / safeBpm).toInt()

            writeVarLen(tempoTrack, delta)
            tempoTrack.write(0xFF)
            tempoTrack.write(0x51)
            tempoTrack.write(0x03)
            tempoTrack.write((microsPerQuarter shr 16) and 0xFF)
            tempoTrack.write((microsPerQuarter shr 8) and 0xFF)
            tempoTrack.write(microsPerQuarter and 0xFF)
        }
        writeVarLen(tempoTrack, 0L)
        tempoTrack.write(0xFF)
        tempoTrack.write(0x2F)
        tempoTrack.write(0x00)
        writeTrackChunk(out, tempoTrack.toByteArray())

        // Channel Tracks (Notes + Sustain CC 64)
        for (ch in activeChannels) {
            val chNotes = notesByChannel[ch] ?: emptyList()
            val chSustains = sustainByChannel[ch] ?: emptyList()
            val events = ArrayList<RawMidiEvent>(chNotes.size * 2 + chSustains.size)

            val byPitch = chNotes.groupBy { it.pitch.coerceIn(0, 127) }
            for ((pitch, pitchNotes) in byPitch) {
                val sorted = pitchNotes.sortedBy { it.startTick }
                for (i in 0 until sorted.size) {
                    val current = sorted[i]
                    val vel = current.velocity.coerceIn(1, 127)
                    var endTick = current.startTick + current.duration.coerceAtLeast(1L)

                    if (i + 1 < sorted.size) {
                        val nextStart = sorted[i + 1].startTick
                        if (nextStart <= current.startTick) continue
                        if (endTick > nextStart) endTick = nextStart
                    }

                    events.add(RawMidiEvent(current.startTick, byteArrayOf((0x90 or ch).toByte(), pitch.toByte(), vel.toByte())))
                    events.add(RawMidiEvent(endTick, byteArrayOf((0x80 or ch).toByte(), pitch.toByte(), 0)))
                }
            }

            // Add CC 64 Sustain Pedal events
            for (i in 0 until chSustains.size) {
                val se = chSustains[i]
                val ccVal: Byte = if (se.isDown) 127 else 0
                events.add(RawMidiEvent(se.tick, byteArrayOf((0xB0 or ch).toByte(), 64, ccVal)))
            }

            events.sortBy { it.tick }

            val trackBytes = ByteArrayOutputStream(events.size * 4 + 16)
            var lastTick = 0L
            for (i in 0 until events.size) {
                val ev = events[i]
                val delta = (ev.tick - lastTick).coerceAtLeast(0L)
                lastTick = ev.tick
                writeVarLen(trackBytes, delta)
                trackBytes.write(ev.bytes)
            }

            writeVarLen(trackBytes, 0L)
            trackBytes.write(0xFF)
            trackBytes.write(0x2F)
            trackBytes.write(0x00)
            writeTrackChunk(out, trackBytes.toByteArray())
        }

        out.flush()
    }

    fun importMidi(inputStream: InputStream): ImportedMidiData {
        val data = DataInputStream(inputStream.buffered())
        val headerMagic = ByteArray(4)
        data.readFully(headerMagic)
        if (String(headerMagic) != "MThd") {
            throw IllegalArgumentException("Not a valid MIDI file")
        }

        val headerLen = data.readInt()
        data.readUnsignedShort() // format
        val numTracks = data.readUnsignedShort()
        val division = data.readUnsignedShort()
        if (headerLen > 6) data.skipBytes(headerLen - 6)

        val ticksPerQuarter = if ((division and 0x8000) == 0) division.coerceAtLeast(1) else 480
        val tickScale = TICKS_PER_QUARTER.toDouble() / ticksPerQuarter.toDouble()

        val importedNotes = ArrayList<MidiNote>(100_000)
        val importedTempos = ArrayList<TempoEvent>()
        val importedSustains = ArrayList<SustainEvent>()
        var hasChannel10 = false

        for (t in 0 until numTracks) {
            val chunkMagic = ByteArray(4)
            if (data.read(chunkMagic) < 4) break
            val chunkLen = data.readInt()
            val trackData = ByteArray(chunkLen)
            data.readFully(trackData)

            if (String(chunkMagic) != "MTrk") continue

            val activeNoteMap = HashMap<Int, Pair<Long, Int>>()
            var pos = 0
            var currentTick = 0L
            var runningStatus = 0

            while (pos < trackData.size) {
                val deltaRes = readVarLen(trackData, pos)
                currentTick += deltaRes.first
                pos = deltaRes.second
                if (pos >= trackData.size) break

                var statusByte = trackData[pos].toInt() and 0xFF
                if (statusByte < 0x80) {
                    statusByte = runningStatus
                } else {
                    pos++
                    if (statusByte < 0xF0) runningStatus = statusByte
                }

                val eventType = statusByte and 0xF0
                val channel = statusByte and 0x0F
                val scaledTick = (currentTick * tickScale).toLong()

                if (eventType == 0x90 || eventType == 0x80) {
                    if (pos + 1 >= trackData.size) break
                    val pitch = trackData[pos].toInt() and 0x7F
                    val velocity = trackData[pos + 1].toInt() and 0x7F
                    pos += 2

                    val key = (channel shl 8) or pitch
                    if (eventType == 0x90 && velocity > 0) {
                        if (channel == 9) hasChannel10 = true
                        val existing = activeNoteMap[key]
                        if (existing != null) {
                            val prevDur = (scaledTick - existing.first).coerceAtLeast(1L)
                            importedNotes.add(MidiNote(pitch, existing.first, prevDur, existing.second, channel))
                        }
                        activeNoteMap[key] = Pair(scaledTick, velocity)
                    } else {
                        val existing = activeNoteMap.remove(key)
                        if (existing != null) {
                            val dur = (scaledTick - existing.first).coerceAtLeast(1L)
                            importedNotes.add(MidiNote(pitch, existing.first, dur, existing.second, channel))
                        }
                    }
                } else if (eventType == 0xB0) {
                    if (pos + 1 >= trackData.size) break
                    val ccNum = trackData[pos].toInt() and 0x7F
                    val ccVal = trackData[pos + 1].toInt() and 0x7F
                    pos += 2
                    if (ccNum == 64) {
                        importedSustains.add(SustainEvent(scaledTick, ccVal >= 64, channel))
                    }
                } else if (eventType == 0xA0 || eventType == 0xE0) {
                    pos += 2
                } else if (eventType == 0xC0 || eventType == 0xD0) {
                    pos += 1
                } else if (statusByte == 0xFF) {
                    if (pos + 1 >= trackData.size) break
                    val metaType = trackData[pos].toInt() and 0xFF
                    pos++
                    val lenRes = readVarLen(trackData, pos)
                    val metaLen = lenRes.first.toInt()
                    pos = lenRes.second
                    if (metaType == 0x51 && metaLen == 3 && pos + 2 < trackData.size) {
                        val micros = ((trackData[pos].toInt() and 0xFF) shl 16) or
                            ((trackData[pos + 1].toInt() and 0xFF) shl 8) or
                            (trackData[pos + 2].toInt() and 0xFF)
                        if (micros > 0) {
                            importedTempos.add(TempoEvent(scaledTick, (60_000_000.0 / micros).toFloat()))
                        }
                    }
                    pos += metaLen
                } else if (statusByte == 0xF0 || statusByte == 0xF7) {
                    val lenRes = readVarLen(trackData, pos)
                    
pos = lenRes.second + lenRes.first.toInt()
} else {
break
}
}
}
if (importedTempos.isEmpty()) importedTempos.add(TempoEvent(0L, 120f))
importedTempos.sortBy { it.tick }
importedSustains.sortBy { it.tick }
return ImportedMidiData(importedNotes, importedTempos, importedSustains, hasChannel10)
}
private fun writeTrackChunk(out: DataOutputStream, bytes: ByteArray) {
out.writeBytes("MThd".replace("MThd", "MTrk"))
out.writeInt(bytes.size)
out.write(bytes)
}
private fun writeVarLen(out: ByteArrayOutputStream, value: Long) {
var v = value
var buffer = (v and 0x7F).toInt()
while ((v shr 7) > 0) {
v = v shr 7
buffer = (buffer shl 8) or ((v and 0x7F).toInt() or 0x80)
}
while (true) {
out.write(buffer and 0xFF)
if ((buffer and 0x80) != 0) buffer = buffer shr 8 else break
}
}
private fun readVarLen(data: ByteArray, startPos: Int): Pair<Long, Int> {
var value = 0L
var pos = startPos
while (pos < data.size) {
val b = data[pos].toInt() and 0xFF
pos++
value = (value shl 7) or (b and 0x7F).toLong()
if ((b and 0x80) == 0) break
}
return Pair(value, pos)
}
}
