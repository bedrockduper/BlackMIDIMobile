package com.bedrock.blackmidi

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

object MidiFileIO {

    private const val TICKS_PER_QUARTER = 480

    private data class RawMidiEvent(
        val tick: Long,
        val status: Int,
        val data1: Int,
        val data2: Int
    )

    // EXPORT: Trims overlapping notes per (channel, pitch) so DAWs like FL Studio Mobile never stretch them
    fun exportMidi(
        outputStream: OutputStream,
        notes: List<MidiNote>,
        includeChannel10: Boolean
    ) {
        val validNotes = notes.filter { includeChannel10 || it.channel != 9 }
        val notesByChannel = validNotes.groupBy { it.channel.coerceIn(0, 15) }
        val activeChannels = notesByChannel.keys.sorted()

        val trackCount = 1 + activeChannels.size
        val out = DataOutputStream(outputStream.buffered())

        out.writeBytes("MThd")
        out.writeInt(6)
        out.writeShort(1)
        out.writeShort(trackCount)
        out.writeShort(TICKS_PER_QUARTER)

        // Track 0: Tempo Track (120 BPM)
        val tempoTrack = ByteArrayOutputStream()
        writeVarLen(tempoTrack, 0L)
        tempoTrack.write(0xFF)
        tempoTrack.write(0x51)
        tempoTrack.write(0x03)
        tempoTrack.write(0x07)
        tempoTrack.write(0xA1)
        tempoTrack.write(0x20)
        writeVarLen(tempoTrack, 0L)
        tempoTrack.write(0xFF)
        tempoTrack.write(0x2F)
        tempoTrack.write(0x00)
        writeTrackChunk(out, tempoTrack.toByteArray())

        for (ch in activeChannels) {
            val chNotes = notesByChannel[ch] ?: continue
            val events = ArrayList<RawMidiEvent>(chNotes.size * 2)

            // Group by pitch and sort by startTick so we can prevent overlapping Note-On/Off pairs
            val byPitch = chNotes.groupBy { it.pitch.coerceIn(0, 127) }
            for ((pitch, pitchNotes) in byPitch) {
                val sorted = pitchNotes.sortedBy { it.startTick }
                for (i in 0 until sorted.size) {
                    val current = sorted[i]
                    val vel = current.velocity.coerceIn(1, 127)
                    var endTick = current.startTick + current.duration.coerceAtLeast(1L)

                    // Clamp endTick if the next note on the same pitch starts before this one ends
                    if (i + 1 < sorted.size) {
                        val nextStart = sorted[i + 1].startTick
                        if (nextStart <= current.startTick) {
                            // Deduplicate identical-tick stacked notes so Note-Off doesn't zero out duration
                            continue
                        }
                        if (endTick > nextStart) {
                            endTick = nextStart
                        }
                    }

                    events.add(RawMidiEvent(current.startTick, 0x90 or ch, pitch, vel))
                    events.add(RawMidiEvent(endTick, 0x80 or ch, pitch, 0))
                }
            }

            // Sort chronologically; Note Off (0x80) always fires before Note On (0x90) at identical ticks
            events.sortWith(compareBy<RawMidiEvent> { it.tick }.thenBy { it.status and 0xF0 })

            val trackBytes = ByteArrayOutputStream(events.size * 4 + 16)
            var lastTick = 0L
            for (i in 0 until events.size) {
                val ev = events[i]
                val delta = (ev.tick - lastTick).coerceAtLeast(0L)
                lastTick = ev.tick
                writeVarLen(trackBytes, delta)
                trackBytes.write(ev.status)
                trackBytes.write(ev.data1)
                trackBytes.write(ev.data2)
            }

            writeVarLen(trackBytes, 0L)
            trackBytes.write(0xFF)
            trackBytes.write(0x2F)
            trackBytes.write(0x00)

            writeTrackChunk(out, trackBytes.toByteArray())
        }

        out.flush()
    }

    // IMPORT: Auto-closes overlapping same-pitch notes when a new Note-On arrives so notes never stretch
    fun importMidi(inputStream: InputStream): Pair<List<MidiNote>, Boolean> {
        val data = DataInputStream(inputStream.buffered())
        val headerMagic = ByteArray(4)
        data.readFully(headerMagic)
        if (String(headerMagic) != "MThd") {
            throw IllegalArgumentException("Not a valid MIDI file")
        }

        val headerLen = data.readInt()
        val format = data.readUnsignedShort()
        val numTracks = data.readUnsignedShort()
        val division = data.readUnsignedShort()
        if (headerLen > 6) {
            data.skipBytes(headerLen - 6)
        }

        val ticksPerQuarter = if ((division and 0x8000) == 0) division.coerceAtLeast(1) else 480
        val tickScale = TICKS_PER_QUARTER.toDouble() / ticksPerQuarter.toDouble()

        val importedNotes = ArrayList<MidiNote>(100_000)
        var hasChannel10 = false

        for (t in 0 until numTracks) {
            val chunkMagic = ByteArray(4)
            if (data.read(chunkMagic) < 4) break
            val chunkLen = data.readInt()
            val trackData = ByteArray(chunkLen)
            data.readFully(trackData)

            if (String(chunkMagic) != "MTrk") continue

            // Tracks currently open note per (channel, pitch): key = (channel shl 8) or pitch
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
                    if (statusByte < 0xF0) {
                        runningStatus = statusByte
                    }
                }

                val eventType = statusByte and 0xF0
                val channel = statusByte and 0x0F

                if (eventType == 0x90 || eventType == 0x80) {
                    if (pos + 1 >= trackData.size) break
                    val pitch = trackData[pos].toInt() and 0x7F
                    val velocity = trackData[pos + 1].toInt() and 0x7F
                    pos += 2

                    val key = (channel shl 8) or pitch
                    val scaledTick = (currentTick * tickScale).toLong()

                    if (eventType == 0x90 && velocity > 0) {
                        if (channel == 9) hasChannel10 = true

                        // Anti-overlap fix: if a note on this pitch/channel is already open, close it cleanly right here
                        val existing = activeNoteMap[key]
                        if (existing != null) {
                            val prevDuration = (scaledTick - existing.first).coerceAtLeast(1L)
                            importedNotes.add(
                                MidiNote(
                                    pitch = pitch,
                                    startTick = existing.first,
                                    duration = prevDuration,
                                    velocity = existing.second,
                                    channel = channel
                                )
                            )
                        }
                        activeNoteMap[key] = Pair(scaledTick, velocity)
                    } else {
                        // Standard Note Off (or Note On with velocity 0)
                        val existing = activeNoteMap.remove(key)
                        if (existing != null) {
                            val duration = (scaledTick - existing.first).coerceAtLeast(1L)
                            importedNotes.add(
                                MidiNote(
                                    pitch = pitch,
                                    startTick = existing.first,
                                    duration = duration,
                                    velocity = existing.second,
                                    channel = channel
                                )
                            )
                        }
                    }
                } else if (eventType == 0xA0 || eventType == 0xB0 || eventType == 0xE0) {
                    pos += 2
                } else if (eventType == 0xC0 || eventType == 0xD0) {
                    pos += 1
                } else if (statusByte == 0xFF) {
                    if (pos >= trackData.size) break
                    pos++
                    val lenRes = readVarLen(trackData, pos)
                    pos = lenRes.second + lenRes.first.toInt()
                } else if (statusByte == 0xF0 || statusByte == 0xF7) {
                    val lenRes = readVarLen(trackData, pos)
                    pos = lenRes.second + lenRes.first.toInt()
                } else {
                    break
                }
            }
        }

        return Pair(importedNotes, hasChannel10)
    }

    private fun writeTrackChunk(out: DataOutputStream, bytes: ByteArray) {
        out.writeBytes("MTrk")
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
            if ((buffer and 0x80) != 0) {
                buffer = buffer shr 8
            } else {
                break
            }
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
