# Audio formats

Aurora checks the file itself. A filename or a server's quality label does not guarantee playback.

## Lossless files besides FLAC and ALAC

On Android, Aurora decodes these itself, because neither Android nor the bundled FFmpeg decoder can open them:

| Input | Samples | Notes |
| --- | --- | --- |
| AIFF and AIFC (`.aiff`, `.aif`, `.aifc`) | 8 to 32-bit integer, 32 and 64-bit float | Big and little endian. 64-bit float is rounded to 32-bit float. Compressed AIFC is rejected. |
| Monkey's Audio (`.ape`) | 8, 16 and 24-bit, mono or stereo | Version 3.95 and newer, every compression level. 32-bit files and older versions are rejected. |
| WavPack (`.wv`) | 8 to 32-bit integer, 32-bit float | Versions 4 and 5. Hybrid files play without their `.wvc` correction file, so they stay lossy. DSD in WavPack is rejected. |
| True Audio (`.tta`) | 8 to 24-bit integer | Version 1. Encrypted files are rejected. |

All of them seek to the exact sample. Eight-bit samples are widened to 16 bits. More than two channels follow the same rules as in other files. Signal Path shows the format and bit depth of the file, not of the decoded samples. ReplayGain scanning, vocal analysis and A/B comparison read these files too. Few renderers and cast devices know these formats, so they get them converted to 48 kHz, 16-bit stereo WAV, also when the original file is chosen. A high-resolution file loses its extra resolution on that way.

A file that was cut off, for example by a broken download, plays and seeks up to the place where it ends.

Tags come from ID3, APEv2 and the AIFF name and author chunks. The tag editor can change AIFF tags, but not those of `.ape`, `.wv` and `.tta` files.

A block of a WavPack or TTA file whose checksum is wrong plays as silence. Monkey's Audio keeps one checksum for many seconds of sound, so Aurora only notices damage there when samples leave their range.

The highest Monkey's Audio levels ("extra high" and "insane") need much more processing than any other format, and seeking in them takes longer. A slow phone may not keep up with a high-resolution file at "insane".

### Not playable on Android

WMA, TAK, Musepack, OptimFROG and Shorten. The FFmpeg library that Aurora ships for Android contains decoders for AAC, AC-3, E-AC-3, ALAC, DTS, FLAC, MLP, TrueHD, MP3, A-law and µ-law, and nothing else. Local Library leaves these files out. Convert them to FLAC to play them. The desktop app has a complete FFmpeg and plays most of them.

### FFmpeg on Android

Normal playback, crossfades and mixes use the phone's decoder first and FFmpeg for what the phone can't decode, such as ALAC on some phones. Exclusive USB output prefers FFmpeg. With high-resolution output on, both hand over 32-bit float samples.

## DSD files

| Input | Rates | Channels | Playback output |
| --- | --- | --- | --- |
| DSF, raw DSD | DSD64–1024 | Mono or stereo | 176.4 kHz float PCM, or stereo raw USB |
| DFF, raw DSD | DSD64–1024 | Mono or stereo | 176.4 kHz float PCM, or stereo raw USB |

These rates are 2.8224, 5.6448, 11.2896, 22.5792 and 45.1584 MHz. DSF supports both bit orders with 4096-byte channel blocks. DFF supports mono or left/right stereo.

Playback converts DSD to PCM by default. The normal processing rack and PCM output controls then apply. Signal Path shows the original rate and conversion. The final device rate can differ from 176.4 kHz.

The decoder uses a 48 kHz low-pass filter with 512–8192 taps. It restores filter history when seeking. High-rate files require more CPU; real-time performance depends on the device and enabled processing.

DSF ID3 tags and DFF title/artist chunks are read during playback and local scanning. Local Library also checks visible MediaStore files ending in `.dsf` or `.dff`. Android storage permissions still apply: files hidden from MediaStore cannot be discovered by this scan.

The original Sony DSF specification lists DSD64 and DSD128. Higher rates use the same container layout with higher rate values.

## Raw USB output

Choose **Direct → DSD files → DoP or Native** in USB output settings, then restart Aurora. Raw output bypasses PCM effects and software volume. Use the DAC's own volume control. Playback stops if the raw route is unavailable.

The FiiO KA13 has been tested through native DSD256 and DoP128. Clean left/right listening checks cover DSD64; higher-rate checks cover USB transfers, clocks and playback controls.

**Experimental DSD** enables other DACs and rates up to DSD1024. It is off by default. This is an unverified hardware path, not a compatibility guarantee. It requires high-speed USB Audio Class 2, a supported clock and enough packet capacity. Native output currently requires a Type I raw-data alternate setting with 32-bit slots and MSB-first DSD packing. Vendor-specific mode commands and other native layouts are unsupported. DoP capability cannot be inferred from PCM rate support alone.

For community testing, disconnect headphones first and confirm the DAC switches into DSD mode. Start at low DAC volume for listening. Report the phone, DAC model, DSD rate, DoP/native mode, Experimental DSD setting, DAC mode indicator and Signal Path report. Note whether pause, seeking and reconnection work.

## DST and SACD images

DST-compressed DFF supports unsegmented mono/stereo DSD64. Other DST segmentation modes are rejected. Stereo SACD ISO tracks can be imported from Library & sources without extracting the whole image. SACD support has synthetic-image tests; compatibility with a broad collection of authored images is not yet verified. The same DST limits apply.

## Limits

- 48 kHz-family DSD rates and multichannel DSD are unsupported.
- PCM-to-DSD conversion is not implemented.
- Network Direct and Processed output currently reject DSD files. Convert them to a supported PCM format first.
- Remote files need working byte-range seeking for metadata and playback seeks. Incomplete or inconsistent containers are rejected.

## Format references

- [Sony DSF format specification](https://dsd-guide.com/sites/default/files/white-papers/DSFFileFormatSpec_E.pdf)
- [Philips DSDIFF 1.5 specification](https://www.sonicstudio.com/pdf/dsd/DSDIFF_1.5_Spec.pdf)
- [FFmpeg DSF reader](https://ffmpeg.org/doxygen/trunk/dsfdec_8c_source.html)
- [DoP 1.1 specification](https://dsd-guide.com/sites/default/files/white-papers/DoP_openStandard_1v1.pdf)
