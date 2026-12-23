# Graph Report - v-rtice-  (2026-12-23)

## Corpus Check
- 64 files · ~57,679 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 15 file(s) not represented in the graph (top: .xml 11, (none) 1, .properties 1)

## Summary
- 1402 nodes · 3574 edges · 66 communities (26 shown, 40 thin omitted)
- Extraction: 97% EXTRACTED · 3% INFERRED · 0% AMBIGUOUS · INFERRED: 117 edges (avg confidence: 0.85)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `5da00d2b`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- .buildPanel
- TimelineView
- HomeScreen
- FragMp4Muxer
- Recorder
- RtmpPublisher
- Vortice
- EditorActivity
- SettingsForm
- StreamService
- PlayerActivity.kt
- Bubble
- MediaRepo.kt
- StreamServer
- GalleryScreen.kt
- PcStreamer
- RecController
- EditorFx.kt
- Layer
- TrayApp.TrayApp
- YouTubeLive
- .dp
- .startExport
- .build
- build.yml
- Project
- EditorStage.kt
- steps
- ShotService
- LiveHub
- Ffmpeg
- StreamServer
- Clip
- HomeScreen.kt
- GainProcessor
- Native
- make_icon.py
- Color
- with
- .matrix
- Nébula
- CfgStream
- LiveHub
- Net.kt
- QrCode.kt
- Listener
- OnSeekBarChangeListener
- OnSeekBarChangeListener
- Vortice.csproj
- Config
- Geo
- Callback

## God Nodes (most connected - your core abstractions)
1. `EditorActivity` - 108 edges
2. `OverlayService` - 49 edges
3. `TimelineView` - 44 edges
4. `SettingsForm` - 42 edges
5. `RtmpPublisher` - 41 edges
6. `Recorder` - 40 edges
7. `PcStreamer` - 34 edges
8. `Cfg` - 33 edges
9. `RecordService` - 30 edges
10. `StreamServer` - 30 edges

## Surprising Connections (you probably didn't know these)
- `Contrato compartido` --references--> `CaptureRequestActivity`  [INFERRED]
  docs/V2.md → app/src/main/java/com/example/screenrec/CaptureRequestActivity.kt
- `Propiedad de archivos (Android)` --references--> `EditorActivity`  [INFERRED]
  docs/V2.md → app/src/main/java/com/example/screenrec/EditorActivity.kt
- `Editor de video nuevo (2026-12-16)` --references--> `OverlayArt`  [INFERRED]
  docs/HANDOFF.md → app/src/main/java/com/example/screenrec/EditorFx.kt
- `Propiedad de archivos (Android)` --references--> `GalleryScreen`  [INFERRED]
  docs/V2.md → app/src/main/java/com/example/screenrec/GalleryScreen.kt
- `Editor de video nuevo (2026-12-16)` --references--> `GainProcessor`  [INFERRED]
  docs/HANDOFF.md → app/src/main/java/com/example/screenrec/EditorFx.kt

## Import Cycles
- None detected.

## Communities (66 total, 40 thin omitted)

### Community 0 - ".buildPanel"
Cohesion: 0.05
Nodes (7): Cfg, OverlayService, MaxScroll, QuickTileService, RecordService, Callback, Runnable

### Community 1 - "TimelineView"
Cohesion: 0.06
Nodes (8): DrawOverlay, CanvasView, Stroke, Fmt, ThumbSource, TimelineHost, TimelineView, Hit

### Community 2 - "HomeScreen"
Cohesion: 0.06
Nodes (11): ScrollView, GalleryScreen, Cell, HomeScreen, MainActivity, Screen, MediaRepo, Item (+3 more)

### Community 3 - "FragMp4Muxer"
Cohesion: 0.07
Nodes (3): FragMp4Muxer, GlRepeater, LiveEncoder

### Community 4 - "Recorder"
Cohesion: 0.07
Nodes (5): PauseClock, Recorder, Chunk, Reader, Sample

### Community 5 - "RtmpPublisher"
Cohesion: 0.08
Nodes (6): RtmpPublisher, AmfReader, AmfWriter, ChunkState, Listener, Msg

### Community 11 - "PlayerActivity.kt"
Cohesion: 0.10
Nodes (6): CaptureRequestActivity, PlayerActivity, Contrato compartido, Propiedad de archivos (Android), Reglas generales (todos), Vórtice 2 — contrato de trabajo

### Community 12 - "Bubble"
Cohesion: 0.11
Nodes (8): Bubble, CreateParams, ExcludedFromCapture, ShowWithoutActivation, DrawOverlay, Ink, CreateParams, ShowWithoutActivation

### Community 16 - "StreamServer"
Cohesion: 0.17
Nodes (4): StreamServer, Frame, Port, VideoClients

### Community 18 - "PcStreamer"
Cohesion: 0.16
Nodes (4): PcStreamer, AllUrls, Running, Url

### Community 19 - "RecController"
Cohesion: 0.15
Nodes (7): Countdown, ShowWithoutActivation, RecController, Elapsed, LastFile, Paused, Recording

### Community 21 - "Layer"
Cohesion: 0.21
Nodes (3): OverlayArt, LayerView, Layer

### Community 22 - "TrayApp.TrayApp"
Cohesion: 0.13
Nodes (5): HotkeyWindow, Shot, Folder, Program, TrayApp

### Community 23 - "YouTubeLive"
Cohesion: 0.14
Nodes (4): LoopbackPcm, Rate, YouTubeLive, Running

### Community 25 - ".startExport"
Cohesion: 0.14
Nodes (3): Listener, Runnable, Listener

### Community 27 - ".build"
Cohesion: 0.18
Nodes (5): Built, EditorExport, ExportSettings, FadeMath, SilentWav

### Community 28 - "build.yml"
Cohesion: 0.13
Nodes (6): name, on, push, workflow_dispatch, branches, paths-ignore

### Community 29 - "Project"
Cohesion: 0.16
Nodes (3): Aspects, Project, Track

### Community 31 - "steps"
Cohesion: 0.11
Nodes (17): runs-on, steps, jobs, build, name, on, push, workflow_dispatch (+9 more)

### Community 34 - "LiveHub"
Cohesion: 0.18
Nodes (6): LiveHub, Client, Codecs, Count, Init, Mp4Splitter

### Community 35 - "Ffmpeg"
Cohesion: 0.21
Nodes (7): Ffmpeg, Available, Encoder, LastError, Path, Running, FfmpegArgs

### Community 40 - "GainProcessor"
Cohesion: 0.14
Nodes (7): GainProcessor, Cambio de nombre e icono (2026-12-15), Decisiones, Editor de video nuevo (2026-12-16), Estado, Traspaso de contexto – Vórtice 2 (2026-12-14), Usuario

### Community 42 - "make_icon.py"
Cohesion: 0.22
Nodes (7): android(), arm(), circle_d(), path_d(), render_png(), svg(), windows()

### Community 44 - "with"
Cohesion: 0.15
Nodes (13): runs-on, steps, jobs, build, name, run, uses, with (+5 more)

### Community 46 - "Nébula"
Cohesion: 0.20
Nodes (9): Ajustes por defecto, Compilar el APK (sin instalar nada), Grabar lo que se recibe, Limitaciones, Nébula, Primer uso, Transmitir en vivo a YouTube (Android), Transmitir la pantalla a otro dispositivo (misma red Wi-Fi) (+1 more)

### Community 54 - "Vortice.csproj"
Cohesion: 0.33
Nodes (5): net48, NAudio (2.2.1), QRCoder (1.6.0), ScreenRecorderLib (7.0.1), Microsoft.NET.Sdk

## Knowledge Gaps
- **33 isolated node(s):** `ExcludedFromCapture`, `ShowWithoutActivation`, `CreateParams`, `FilePath`, `Path` (+28 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 249 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **40 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `EditorActivity` connect `EditorActivity` to `TimelineView`, `HomeScreen`, `Recorder`, `PlayerActivity.kt`, `.afterStructure`, `GalleryScreen.kt`, `EditorFx.kt`, `Layer`, `.dp`, `.startExport`, `.build`, `Project`, `EditorStage.kt`, `.rebuildRail`, `EditorActivity.kt`, `Clip`?**
  _High betweenness centrality (0.197) - this node is a cross-community bridge._
- **Are the 2 inferred relationships involving `EditorActivity` (e.g. with `Project` and `Propiedad de archivos (Android)`) actually correct?**
  _`EditorActivity` has 2 INFERRED edges - model-reasoned connections that need verification._
- **What connects `ExcludedFromCapture`, `ShowWithoutActivation`, `CreateParams` to the rest of the system?**
  _33 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `.buildPanel` be split into smaller, more focused modules?**
  _Cohesion score 0.05011328801812608 - nodes in this community are weakly interconnected._
- **Why does `PcStreamer` connect `PcStreamer` to `FragMp4Muxer`, `Vortice`, `SettingsForm`, `StreamServer`, `RecController`, `TrayApp.TrayApp`, `YouTubeLive`, `LiveHub`, `Ffmpeg`, `Config`?**
  _High betweenness centrality (0.090) - this node is a cross-community bridge._
- **Should `TimelineView` be split into smaller, more focused modules?**
  _Cohesion score 0.06227106227106227 - nodes in this community are weakly interconnected._
- **Why does `RtmpPublisher` connect `RtmpPublisher` to `.buildPanel`, `Recorder`, `RtmpPublisher.java`?**
  _High betweenness centrality (0.077) - this node is a cross-community bridge._