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

All of them seek to the exact sample. Eight-bit samples are widened to 16 bits. More than two channels follow the same rules as in other files. Signal Path shows the format and bit depth of the file, not of the decoded samples. ReplayGain scanning, vocal analysis and A/B comparison read these files too. Few renderers and cast devices know these formats, so Aurora converts them. DLNA speakers and Chromecast in Processed mode get the sample rate of the file and up to 24 bits, where the device takes that and the song fits in a 512 MB file. Otherwise they get a simpler form. Chromecast in Direct mode and Aurora receivers always get 48 kHz, 16-bit stereo WAV, so a high-resolution file loses its extra resolution there.

A file that was cut off, for example by a broken download, plays and seeks up to the place where it ends.

Tags come from ID3, APEv2 and the AIFF name and author chunks. The tag editor can change AIFF tags, but not those of `.ape`, `.wv` and `.tta` files.

A block of a WavPack or TTA file whose checksum is wrong plays as silence. Monkey's Audio keeps one checksum for many seconds of sound, so Aurora only notices damage there when samples leave their range.

The highest Monkey's Audio levels ("extra high" and "insane") need much more processing than any other format, and seeking in them takes longer. A slow phone may not keep up with a high-resolution file at "insane".

### Not playable on Android

WMA, TAK, Musepack, OptimFROG and Shorten. The FFmpeg library that Aurora ships for Android contains decoders for AAC, AC-3, E-AC-3, ALAC, DTS, FLAC, MLP, TrueHD, MP3, A-law and µ-law, and nothing else. Local Library leaves these files out. Convert them to FLAC to play them. The desktop app has a complete FFmpeg and plays most of them.

### FFmpeg on Android

Normal playback, crossfades and mixes use the phone's decoder first and FFmpeg for what the phone can't decode, such as ALAC on some phones. Exclusive USB output prefers FFmpeg. With high-resolution output on, both hand over 32-bit float samples.

## Surround files

Files with more than two channels are folded into stereo with the same levels on Android and the desktop. ITU-R BS.775 sets them: left and right count in full, the centre and the surround channels 3 dB lower. The bass channel (LFE) is left out. The stereo is then turned down by the power that the channels can add up to, which is 3.0 dB for 5.1. Layouts with more channels than the standard covers extend it with the same levels, and 7.1 is turned down by 4.0 dB. A limiter holds the rare peaks above full scale when channels line up.

ReplayGain scanning measures this stereo. When the gain comes from a tag, whose peak describes the separate channels, Aurora leaves room for what the fold can add to it.

On the desktop, files whose channels have no side that Aurora knows are folded by FFmpeg's own levels. Signal Path says which of the two is used. Android keeps all channels when the output takes them and no Aurora processing is on, and then ReplayGain can only turn the song down. A scanned level is that of the stereo, so such a song can play 3 to 5 dB louder than the rest.

The desktop reads from the file which speaker each channel is for. Android only knows how many channels there are and takes the usual layout for that number, so in a file with a rarer one, such as 3.1, the centre or the bass channel can end up on one side.

## DSD files

| Input | Rates | Channels | Playback output |
| --- | --- | --- | --- |
| DSF, raw DSD | DSD64–1024 | Mono or stereo | 176.4 kHz float PCM, or stereo raw USB on Android |
| DFF, raw DSD | DSD64–1024 | Mono or stereo | 176.4 kHz float PCM, or stereo raw USB on Android |

These rates are 2.8224, 5.6448, 11.2896, 22.5792 and 45.1584 MHz. DSF supports both bit orders with 4096-byte channel blocks. DFF supports mono or left/right stereo.

Playback converts DSD to PCM by default. The normal processing rack and PCM output controls then apply. Signal Path shows the original rate and conversion. The final device rate can differ from 176.4 kHz.

The decoder uses a 48 kHz low-pass filter with 512–8192 taps. It is the same filter on Android and on the desktop, except that the desktop converts DSD1024 to 352.8 kHz with FFmpeg, which takes half the CPU time. It restores filter history when seeking. High-rate files require more CPU; real-time performance depends on the device and enabled processing.

DSF ID3 tags and DFF title/artist chunks are read during playback and local scanning. On Android, Local Library also checks visible MediaStore files ending in `.dsf` or `.dff`. Android storage permissions still apply: files hidden from MediaStore cannot be discovered by this scan.

The original Sony DSF specification lists DSD64 and DSD128. Higher rates use the same container layout with higher rate values.

## Raw USB output on Android

Choose **Direct → DSD files → DoP or Native** in USB output settings, then restart Aurora. Raw output bypasses PCM effects and software volume. Use the DAC's own volume control. Playback stops if the raw route is unavailable.

The FiiO KA13 has been tested through native DSD256 and DoP128. Clean left/right listening checks cover DSD64; higher-rate checks cover USB transfers, clocks and playback controls.

**Experimental DSD** enables other DACs and rates up to DSD1024. It is off by default. This is an unverified hardware path, not a compatibility guarantee. It requires high-speed USB Audio Class 2, a supported clock and enough packet capacity. Native output currently requires a Type I raw-data alternate setting with 32-bit slots and MSB-first DSD packing. Vendor-specific mode commands and other native layouts are unsupported. DoP capability cannot be inferred from PCM rate support alone.

For community testing, disconnect headphones first and confirm the DAC switches into DSD mode. Start at low DAC volume for listening. Report the phone, DAC model, DSD rate, DoP/native mode, Experimental DSD setting, DAC mode indicator and Signal Path report. Note whether pause, seeking and reconnection work.

## DoP on the desktop

On Windows and Linux an exclusive output can send DSD64, DSD128 and DSD256 as DoP, at 176.4, 352.8 and 705.6 kHz with at least 24 bits. It is off by default, and its switch is under Audio output when exclusive mode is on. With DoP the bits go out unchanged, so the equalizer, effects, ReplayGain, crossfade and the volume in Aurora do not apply. Volume has to be at 100 percent, or be set in the DAC itself. If anything stands in the way, such as shared output, another speed or pitch, or a device that does not take the rate, the song plays as PCM. macOS has no exclusive output and always plays PCM.

A device that takes the PCM rate does not have to know DoP, and it cannot be asked. One that does not know it plays the carrier as noise. Turn the volume of your amplifier down first and check that the DAC shows DSD. The desktop output has been tested with simulated devices, not with a DAC.

## Bit-perfect check on Windows

In exclusive mode, Signal Path compares the song as it was decoded with the samples in the buffer that Aurora hands to WASAPI. It works on whatever is playing, for as long as the page is open, and shows how much it has compared. "Unchanged so far" means that every compared sample was identical.

It says nothing about whether the file was decoded correctly, about timing, or about what the Windows driver, the cable and the DAC do afterwards. Short fades and crossfades are left out of the comparison, and silence alone never counts as a result. Volume, ReplayGain, effects and dither change the samples, so "The music was changed" is expected while you use them. That result stays until the song ends or you press "Start over", also after you turn the setting off.

A mono file goes to both sides, which the verdict of the page counts as a change. The check begins after that step, so it can still say "Unchanged so far".

Shared mode, Linux, macOS and Android have no check yet.

## DST and SACD images

DST-compressed DFF supports unsegmented mono/stereo DSD64. Other DST segmentation modes are rejected. On Android, stereo SACD ISO tracks can be imported from Library & sources without extracting the whole image. The desktop app lists the tracks of images in the music folders. SACD support has synthetic-image tests; compatibility with a broad collection of authored images is not yet verified. The same DST limits apply.

## Limits

- 48 kHz-family DSD rates and multichannel DSD are unsupported on Android. The desktop plays them as PCM through FFmpeg.
- PCM-to-DSD conversion is not implemented.
- Network Direct and Processed output currently reject DSD files. Convert them to a supported PCM format first.
- Remote files need working byte-range seeking for metadata and playback seeks. Incomplete or inconsistent containers are rejected.

## Format references

- [Sony DSF format specification](https://dsd-guide.com/sites/default/files/white-papers/DSFFileFormatSpec_E.pdf)
- [Philips DSDIFF 1.5 specification](https://www.sonicstudio.com/pdf/dsd/DSDIFF_1.5_Spec.pdf)
- [FFmpeg DSF reader](https://ffmpeg.org/doxygen/trunk/dsfdec_8c_source.html)
- [DoP 1.1 specification](https://dsd-guide.com/sites/default/files/white-papers/DoP_openStandard_1v1.pdf)
