package com.example.data

import com.example.domain.*
import org.json.JSONArray
import org.json.JSONObject

object ProjectJsonCodec {

    fun toJson(project: DvdProject): JSONObject {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("id", project.id)
        root.put("name", project.name)
        root.put("discLabel", project.discLabel)
        root.put("mode", project.mode.name)
        root.put("capacityPreset", project.capacityPreset.name)
        root.put("customCapacityBytes", project.customCapacityBytes)
        root.put("createdAtMs", project.createdAtMs)
        root.put("updatedAtMs", project.updatedAtMs)
        root.put("albumTitle", project.albumTitle)
        root.put("albumArtist", project.albumArtist)
        root.put("outputFolderUri", project.outputFolderUri)
        root.put("videoDefaults", settingsToJson(project.videoDefaults))

        val titlesArr = JSONArray()
        project.videoTitles.forEach { t ->
            titlesArr.put(JSONObject().apply {
                put("id", t.id)
                put("titleNumber", t.titleNumber)
                put("titleName", t.titleName)
                put("fileName", t.fileName)
                put("sourceUri", t.sourceUri)
                put("durationMs", t.durationMs)
                put("fileSizeBytes", t.fileSizeBytes)
                put("width", t.width)
                put("height", t.height)
                put("mimeType", t.mimeType)
                put("settings", settingsToJson(t.settings))
            })
        }
        root.put("videoTitles", titlesArr)

        val audioArr = JSONArray()
        project.audioTracks.forEach { a ->
            audioArr.put(JSONObject().apply {
                put("id", a.id)
                put("groupNumber", a.groupNumber)
                put("trackNumber", a.trackNumber)
                put("fileName", a.fileName)
                put("sourceUri", a.sourceUri)
                put("title", a.title)
                put("artist", a.artist)
                put("album", a.album)
                put("durationMs", a.durationMs)
                put("sampleRateHz", a.sampleRateHz)
                put("bitDepth", a.bitDepth)
                put("channels", a.channels)
                put("fileSizeBytes", a.fileSizeBytes)
                put("format", a.format)
                put("mlpExperimental", a.mlpExperimental)
            })
        }
        root.put("audioTracks", audioArr)

        val chapArr = JSONArray()
        project.chapters.forEach { c ->
            chapArr.put(JSONObject().apply {
                put("id", c.id)
                put("titleId", c.titleId)
                put("name", c.name)
                put("timestampMs", c.timestampMs)
            })
        }
        root.put("chapters", chapArr)

        val subArr = JSONArray()
        project.subtitles.forEach { s ->
            subArr.put(JSONObject().apply {
                put("id", s.id)
                put("titleId", s.titleId)
                put("fileName", s.fileName)
                put("sourceUri", s.sourceUri)
                put("language", s.language)
                put("verticalOffsetPx", s.verticalOffsetPx)
                val cuesArr = JSONArray()
                s.cues.forEach { cue ->
                    cuesArr.put(JSONObject().apply {
                        put("index", cue.index)
                        put("startMs", cue.startMs)
                        put("endMs", cue.endMs)
                        put("text", cue.text)
                    })
                }
                put("cues", cuesArr)
            })
        }
        root.put("subtitles", subArr)

        val menuObj = JSONObject().apply {
            put("menuType", project.menuConfig.menuType)
            put("templateName", project.menuConfig.templateName)
            put("aspectRatio", project.menuConfig.aspectRatio)
            put("backgroundTitle", project.menuConfig.backgroundTitle)
            put("backgroundSubtitle", project.menuConfig.backgroundSubtitle)
            put("backgroundImageUri", project.menuConfig.backgroundImageUri)
            put("hasMotionBackground", project.menuConfig.hasMotionBackground)
            val btnArr = JSONArray()
            project.menuConfig.buttons.forEach { b ->
                btnArr.put(JSONObject().apply {
                    put("id", b.id)
                    put("label", b.label)
                    put("targetType", b.targetType)
                    put("targetIndex", b.targetIndex)
                    put("xPercent", b.xPercent)
                    put("yPercent", b.yPercent)
                })
            }
            put("buttons", btnArr)
        }
        root.put("menuConfig", menuObj)
        return root
    }

    fun fromJson(json: JSONObject, savedFilePath: String = ""): DvdProject {
        val defaults = json.optJSONObject("videoDefaults")?.let { settingsFromJson(it) } ?: VideoConversionSettings()
        val titles = mutableListOf<VideoTitle>()
        json.optJSONArray("videoTitles")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                titles.add(
                    VideoTitle(
                        id = o.optString("id"),
                        titleNumber = o.optInt("titleNumber", i + 1),
                        titleName = o.optString("titleName", "Title ${i + 1}"),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        durationMs = o.optLong("durationMs", 0L),
                        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                        width = o.optInt("width", 0),
                        height = o.optInt("height", 0),
                        mimeType = o.optString("mimeType"),
                        settings = o.optJSONObject("settings")?.let { settingsFromJson(it) } ?: defaults
                    )
                )
            }
        }
        val audio = mutableListOf<AudioTrack>()
        json.optJSONArray("audioTracks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                audio.add(
                    AudioTrack(
                        id = o.optString("id"),
                        groupNumber = o.optInt("groupNumber", 1),
                        trackNumber = o.optInt("trackNumber", i + 1),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        title = o.optString("title", "Track ${i + 1}"),
                        artist = o.optString("artist"),
                        album = o.optString("album"),
                        durationMs = o.optLong("durationMs", 0L),
                        sampleRateHz = o.optInt("sampleRateHz", 48000),
                        bitDepth = o.optInt("bitDepth", 24),
                        channels = o.optInt("channels", 2),
                        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                        format = o.optString("format", "WAV"),
                        mlpExperimental = o.optBoolean("mlpExperimental", false)
                    )
                )
            }
        }
        val chapters = mutableListOf<ChapterEntry>()
        json.optJSONArray("chapters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                chapters.add(
                    ChapterEntry(
                        id = o.optString("id"),
                        titleId = o.optString("titleId"),
                        name = o.optString("name", "Chapter ${i + 1}"),
                        timestampMs = o.optLong("timestampMs", 0L)
                    )
                )
            }
        }
        val subs = mutableListOf<SubtitleTrack>()
        json.optJSONArray("subtitles")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cues = mutableListOf<SubtitleCue>()
                o.optJSONArray("cues")?.let { ca ->
                    for (j in 0 until ca.length()) {
                        val c = ca.getJSONObject(j)
                        cues.add(
                            SubtitleCue(
                                index = c.optInt("index", j + 1),
                                startMs = c.optLong("startMs", 0L),
                                endMs = c.optLong("endMs", 0L),
                                text = c.optString("text")
                            )
                        )
                    }
                }
                subs.add(
                    SubtitleTrack(
                        id = o.optString("id"),
                        titleId = o.optString("titleId"),
                        fileName = o.optString("fileName"),
                        sourceUri = o.optString("sourceUri"),
                        language = o.optString("language", "en"),
                        cues = cues,
                        verticalOffsetPx = o.optInt("verticalOffsetPx", 24)
                    )
                )
            }
        }
        val menuConfig = json.optJSONObject("menuConfig")?.let { m ->
            val btns = mutableListOf<MenuButton>()
            m.optJSONArray("buttons")?.let { ba ->
                for (i in 0 until ba.length()) {
                    val b = ba.getJSONObject(i)
                    btns.add(
                        MenuButton(
                            id = b.optString("id"),
                            label = b.optString("label", "Button ${i + 1}"),
                            targetType = b.optString("targetType", "TITLE"),
                            targetIndex = b.optInt("targetIndex", 1),
                            xPercent = b.optInt("xPercent", 15),
                            yPercent = b.optInt("yPercent", 40)
                        )
                    )
                }
            }
            MenuConfig(
                menuType = m.optString("menuType", "Main Menu"),
                templateName = m.optString("templateName", "Classic Indigo Title Menu"),
                aspectRatio = m.optString("aspectRatio", "16:9"),
                backgroundTitle = m.optString("backgroundTitle", "DVD Author Studio"),
                backgroundSubtitle = m.optString("backgroundSubtitle", "Select a title or audio group"),
                backgroundImageUri = m.optString("backgroundImageUri"),
                hasMotionBackground = m.optBoolean("hasMotionBackground", false),
                buttons = btns
            )
        } ?: MenuConfig()

        return DvdProject(
            id = json.optString("id"),
            name = json.optString("name", "Untitled_DVD"),
            discLabel = json.optString("discLabel", "DVD_AUTHOR_STUDIO"),
            mode = runCatching { ProjectMode.valueOf(json.optString("mode")) }.getOrDefault(ProjectMode.DVD_VIDEO),
            capacityPreset = runCatching { DiscCapacityPreset.valueOf(json.optString("capacityPreset")) }.getOrDefault(DiscCapacityPreset.DVD_5),
            customCapacityBytes = json.optLong("customCapacityBytes", 4700000000L),
            createdAtMs = json.optLong("createdAtMs", System.currentTimeMillis()),
            updatedAtMs = json.optLong("updatedAtMs", System.currentTimeMillis()),
            albumTitle = json.optString("albumTitle"),
            albumArtist = json.optString("albumArtist"),
            outputFolderUri = json.optString("outputFolderUri"),
            savedFilePath = savedFilePath,
            videoTitles = titles,
            audioTracks = audio,
            chapters = chapters,
            subtitles = subs,
            menuConfig = menuConfig,
            videoDefaults = defaults
        )
    }

    private fun settingsToJson(s: VideoConversionSettings): JSONObject = JSONObject().apply {
        put("standard", s.standard.name)
        put("aspectRatio", s.aspectRatio)
        put("videoBitrateKbps", s.videoBitrateKbps)
        put("maxBitrateKbps", s.maxBitrateKbps)
        put("gopSize", s.gopSize)
        put("profileLevel", s.profileLevel)
        put("pixelFormat", s.pixelFormat)
        put("frameRateLabel", s.frameRateLabel)
        put("scanMode", s.scanMode)
        put("scalingMode", s.scalingMode)
        put("deinterlace", s.deinterlace)
        put("cropEnabled", s.cropEnabled)
        put("padEnabled", s.padEnabled)
        put("audioCodec", s.audioCodec)
        put("audioChannelLayout", s.audioChannelLayout)
        put("audioBitrateKbps", s.audioBitrateKbps)
        put("audioSampleRateHz", s.audioSampleRateHz)
        put("audioDelayMs", s.audioDelayMs)
        put("audioNormalize", s.audioNormalize)
        put("audioLanguage", s.audioLanguage)
    }

    private fun settingsFromJson(o: JSONObject): VideoConversionSettings = VideoConversionSettings(
        standard = runCatching { TvStandard.valueOf(o.optString("standard")) }.getOrDefault(TvStandard.NTSC),
        aspectRatio = o.optString("aspectRatio", "16:9"),
        videoBitrateKbps = o.optInt("videoBitrateKbps", 4500),
        maxBitrateKbps = o.optInt("maxBitrateKbps", 8500),
        gopSize = o.optInt("gopSize", 15),
        profileLevel = o.optString("profileLevel", "MP@ML"),
        pixelFormat = o.optString("pixelFormat", "yuv420p"),
        frameRateLabel = o.optString("frameRateLabel", "29.97 fps (NTSC)"),
        scanMode = o.optString("scanMode", "Progressive"),
        scalingMode = o.optString("scalingMode", "Letterbox"),
        deinterlace = o.optBoolean("deinterlace", false),
        cropEnabled = o.optBoolean("cropEnabled", false),
        padEnabled = o.optBoolean("padEnabled", true),
        audioCodec = o.optString("audioCodec", "AC-3"),
        audioChannelLayout = o.optString("audioChannelLayout", "Stereo (2.0)"),
        audioBitrateKbps = o.optInt("audioBitrateKbps", 224),
        audioSampleRateHz = o.optInt("audioSampleRateHz", 48000),
        audioDelayMs = o.optInt("audioDelayMs", 0),
        audioNormalize = o.optBoolean("audioNormalize", true),
        audioLanguage = o.optString("audioLanguage", "en")
    )
}
