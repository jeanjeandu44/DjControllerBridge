# DJ Controller Bridge

An Android MIDI bridge that allows unsupported USB DJ controllers to work with Android DJ applications by translating their MIDI messages into those expected by a supported virtual controller.

## Overview

Many Android DJ applications support only a limited selection of physical MIDI controllers.

**DJ Controller Bridge** aims to solve this compatibility problem by exposing a virtual MIDI controller to Android DJ applications and translating incoming MIDI messages from an unsupported physical controller into the corresponding messages expected by the virtual controller.

The virtual device currently identifies itself as a **Pioneer DDJ-WeGO2**.

The intended setup is simple:

```text
Physical DJ Controller
        |
     USB OTG
        |
   Android Phone
        |
 DJ Controller Bridge
        |
 Virtual MIDI Device
 (Pioneer DDJ-WeGO2)
        |
    DJ Application
```

The project is primarily intended for applications such as Cross DJ / Mixvibes, but the architecture is not inherently limited to a particular DJ application.

## Features

### MIDI communication

- USB MIDI device discovery through Android's MIDI API.
- Physical controller connection and port management.
- Virtual MIDI device registration through `MidiDeviceService`.
- MIDI message forwarding between physical and virtual devices.
- MIDI stream framing, including running status, System Exclusive (SysEx), and real-time messages.
- MIDI message translation between different controller layouts.
- Basic diagnostic logging.

### Controller translation

The current implementation includes controller-specific translation logic.

| Physical controller | Target profile | Implementation |
|---|---|---|
| Numark DJ2GO2 | Pioneer DDJ-WeGO2 | Manual MIDI translation |
| Vestax Spin 2 / Casio XW-J1 | Pioneer DDJ-WeGO2 | Manual MIDI translation |

The translation layer handles several types of controls:

- Buttons (Play, Cue, Sync, Load, Hot Cues, Samplers, etc.).
- Crossfaders.
- Channel volume faders.
- EQ controls.
- Jog wheels and jog touch events.

The exact control coverage varies between controllers.

## How It Works

The application relies on Android's MIDI framework, which manages MIDI devices and their connections.

The architecture consists of three main components.

### 1. HardwareManager

Responsible for physical MIDI hardware discovery.

Responsibilities:
- Scan registered Android MIDI devices.
- Identify supported physical controllers.
- Notify the UI when a controller is detected.
- Manage hardware-related operations.

### 2. DJController

Represents the connected physical DJ controller.

Responsibilities:
- Open and manage the physical MIDI device.
- Acquire its input and output ports.
- Receive MIDI messages from the controller.
- Send MIDI messages to the controller.
- Forward incoming messages to the translation layer.

### 3. VirtualController

Implements Android's `MidiDeviceService` and exposes the virtual controller to other applications.

Responsibilities:
- Register the virtual MIDI device with Android.
- Receive MIDI messages from connected applications.
- Forward application messages to the physical controller.
- Forward translated physical-controller messages to connected MIDI clients.
- Manage the bridge service lifecycle.

### MIDI Translation

The translation layer converts MIDI messages from the physical controller into messages understood by the target controller profile.

The current implementation uses a combination of:

- Lookup tables for discrete controls.
- Dedicated translators for continuous controls.
- MIDI mapping parsers for Mixxx and Mixvibes mapping formats.
- MIDI message framing to reconstruct complete messages from incoming byte streams.

For performance-sensitive operations such as jog wheel movement, the implementation also uses rate limiting and reusable output buffers.

## Data Flow

### Physical Controller → DJ Application

This is the primary communication path.

1. The physical controller generates a MIDI message.
2. `DJController` receives the message through its MIDI output port.
3. `MidiFramer` reconstructs complete MIDI messages.
4. `MidiRouter` identifies the source controller and applies the corresponding translation.
5. The translated message is forwarded to the output ports of the virtual MIDI device.
6. The connected DJ application receives the message.

### DJ Application → Physical Controller

The reverse communication path is also represented in the architecture.

1. The DJ application sends a MIDI message to the virtual controller.
2. `VirtualController` receives the message through its input port.
3. `MidiFramer` reconstructs the message.
4. The message is passed to `DJController`.
5. The translation layer converts it into the physical controller's MIDI format.
6. The message is sent to the physical controller.

This path is currently under development and requires the reverse translator to be initialized.

## Application Workflow

1. Connect a supported physical DJ controller to the Android device using USB OTG.
2. Launch DJ Controller Bridge.
3. Press **Scan** to discover connected MIDI devices.
4. Confirm the detected controller.
5. The application establishes the physical MIDI connection.
6. Open your DJ application and connect to the virtual MIDI device.

The virtual device advertises itself to Android as:

| Property | Value |
|---|---|
| Manufacturer | Pioneer |
| Product | PIONEER DDJ-WeGO2 |
| Device name | PIONEER DDJ-WeGO2 |
| Input ports | 1 |
| Output ports | 1 |

## Project Structure

```text
src/
├── main/
│   ├── assets/
│   │   └── mappings/
│   │       ├── Mixxx/
│   │       ├── Mixvibes Cross DJ/
│   │       ├── Traktor/
│   │       └── ...
│   │
│   ├── java/com/example/djcontrollerbridge/
│   │   ├── MainActivity.kt
│   │   ├── VirtualController.kt
│   │   ├── HardwareManager.kt
│   │   ├── DJController.kt
│   │   ├── MIDIFramer.kt
│   │   ├── MidiMapping.kt
│   │   ├── ManualMap.kt
│   │   ├── TargetProfile.kt
│   │   ├── TranslatorBuilders.kt
│   │   └── Utils.kt
│   │
│   ├── res/
│   │   └── ...
│   │
│   └── AndroidManifest.xml
│
├── test/
└── androidTest/
```

### Main Components

| Class | Responsibility |
|---|---|
| `MainActivity` | User interface and device connection workflow |
| `VirtualController` | Virtual MIDI device and bridge service |
| `HardwareManager` | Physical MIDI device discovery |
| `DJController` | Physical controller connection and communication |
| `MidiFramer` | MIDI byte-stream reconstruction |
| `MidiRouter` | Controller identification and message routing |
| `ManualMap` | Controller-specific MIDI translation |
| `MidiTranslator` | Bidirectional MIDI lookup-based translation |
| `MixxxMappingParser` | Parsing Mixxx MIDI mapping files |
| `MixvibesMappingParser` | Parsing Mixvibes MIDI mapping files |
| `TargetProfile` | Target controller MIDI bindings |
| `TranslatorBuilder` | Building translators from mapping definitions |

## Technical Requirements

- Android device with USB host / USB OTG support.
- Android MIDI framework support.
- USB-compatible MIDI DJ controller.
- USB OTG adapter or cable.
- Compatible Android DJ application.

The Android manifest declares MIDI support as a required device feature and registers the application as a MIDI device service.

## Current Limitations

This project is still under active development.

Some areas that need further work include:

- Completing bidirectional MIDI translation, including LED feedback.
- Expanding controller compatibility.
- Improving controller identification and automatic mapping selection.
- Improving error handling and connection lifecycle management.
- Validating MIDI latency and performance.
- Testing compatibility across Android versions and DJ applications.
- Adding automated MIDI integration tests.

Not all mapping files and translation utilities currently included in the project are integrated into the active runtime.

## Development Philosophy

The project follows a few basic principles:

- **Minimal hardware:** A physical controller should only require a USB connection to the Android device.
- **Low latency:** MIDI messages should be forwarded and translated with minimal overhead.
- **Separation of concerns:** Hardware management, MIDI communication, translation, and UI logic should remain independent.
- **Extensibility:** Adding support for another controller should primarily involve defining its MIDI mapping rather than changing the bridge architecture.
- **Observability:** Connection status and MIDI communication should be easy to inspect through diagnostic logs.

## Disclaimer

DJ Controller Bridge is an independent project and is not affiliated with Pioneer DJ, Numark, Vestax, Mixvibes, or any of the DJ application developers mentioned above.