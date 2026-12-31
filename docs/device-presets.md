# Measured device presets

The device library combines the existing 5,057 AutoEQ index entries with 1,083
Spinorama speaker entries. Browsing and model search work from bundled indexes;
applying a preset downloads its parametric filter file. Android and desktop share
the library and its indexes.

A preset normally becomes the headphone correction of the output in use. It runs in
front of the equalizer or the rack, stays with that output and never changes the
listener's own settings. It can also be loaded into the parametric equalizer, which
is what device EQ bindings use. Bindings from older versions keep working until
somebody turns them into corrections. Direct USB, bit-perfect output on Android and
original files sent to a network device play without a correction.

- **AutoEQ:** https://github.com/jaakkopasanen/AutoEq
  Preset files are loaded from revision `7ae0f56d53074872b028649617a22bbb4232feb7`.
  The `results/<source>/<measurement rig and form factor>/...` path supplies the
  category. Over-ear/on-ear includes wired, Bluetooth and studio models. In-ear
  includes IEMs and sealed wireless buds; earbud includes unsealed/open-ear models.
  These categories describe the source's measurement form factor, not a complete
  connection-type database. Each result keeps its original measurement source.
- **Spinorama:** https://github.com/pierreaubert/spinorama
  Index revision: `b38d2715441f134a63b737b2fd913d14058a2643`.
  Entries reference actual `datas/eq/<model>/iir-autoeq.txt` files at that revision.
  Symlinks and other filter variants are excluded. The index contains names and
  paths only; the upstream filter files are downloaded on selection.
- **Live squig.link:** the existing IEM measurement and target workflow remains
  separate. It generates filters on the device using its selected IEM target.
  Speaker presets never pass through an IEM target.

Representative speaker sources:

- [Bose SoundLink Revolve, measured by Erin's Audio Corner](https://github.com/pierreaubert/spinorama/blob/b38d2715441f134a63b737b2fd913d14058a2643/datas/eq/Bose%20SoundLink%20Revolve/iir-autoeq.txt)
- [Sonos Roam](https://github.com/pierreaubert/spinorama/blob/b38d2715441f134a63b737b2fd913d14058a2643/datas/eq/Sonos%20Roam/iir-autoeq.txt)
- [JBL 305P Mark ii studio monitor](https://github.com/pierreaubert/spinorama/blob/b38d2715441f134a63b737b2fd913d14058a2643/datas/eq/JBL%20305P%20Mark%20ii/iir-autoeq.txt)

The parser reads the filter files of Equalizer APO, AutoEQ, REW and Poweramp: peaks,
shelves with Q or slope, passes, notches, channel lines, GraphicEQ curves, decimal
commas and disabled filters. Lines it cannot use are listed and left out, the rest is
kept. A correction holds up to 64 filters. A graphic curve becomes third octave bells,
and the preview says how far they stray from it. Poweramp's older low, high and band
types are replaced by the closest shelf or bell.

Speaker presets correct the measured device response; placement, volume, onboard DSP
modes and the listening room can change the result.

The indexes are `autoeq_index.tsv` and `spinorama_index.tsv` in
`core/src/main/resources`. They and the two base addresses in core's
`AutoEqRepository.kt` belong to one revision each. Updates must keep those revisions
consistent and verify representative Bluetooth and studio speaker profiles.
