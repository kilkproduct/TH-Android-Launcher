#!/bin/sh
# Writes the JPEG fixtures the decoder in `crates/tha-data/src/jpeg.rs` is tested against.
#
# The point of these files is that this repository did not write them: ImageMagick's
# libjpeg encoder produces each `.jpg`, and its libjpeg decoder produces the matching
# `.png`. The tests decode both with this crate and compare pixel by pixel, so the
# coefficients, the chroma upsampling and the IDCT are checked against an implementation
# that shares no code with it.
#
# Each file is small on purpose (a few hundred bytes) so the fixtures can live in the
# repository and the comparison can name every pixel it dislikes. The shapes are chosen for
# what they exercise:
#
#   shapes-32x24-420  4:2:0 chroma — the case every encoder defaults to
#   odd-13x11-422     4:2:2 chroma, and a size that is not a multiple of 8 or 16
#   grey-16x16        one component: no colour transform at all
#   smooth-24x24-444  a gradient, where an inexact IDCT shows up as banding
#   flat-16x16-444    large flat areas: DC-only and near-DC blocks
#
# Usage: scripts/make-jpeg-fixtures.sh
set -eu

convert_bin=${CONVERT:-convert}
here=$(dirname "$0")
target="$here/../android/app/src/main/rust/tha-engines/crates/tha-data/tests/data/jpeg"
mkdir -p "$target"

# A reference PNG for every JPEG, in the 8-bit RGB form the crate's PNG reader takes.
reference() {
    "$convert_bin" "$target/$1" -depth 8 "PNG24:$target/$2"
}

"$convert_bin" -size 32x24 xc:'#204060' \
    -fill '#e0c020' -draw 'rectangle 0,0 13,9' \
    -fill '#30c060' -draw 'circle 24,12 24,17' \
    -fill '#c03030' -draw 'rectangle 2,18 29,23' \
    -quality 85 -sampling-factor 2x2 "$target/shapes-32x24-420.jpg"
reference shapes-32x24-420.jpg shapes-32x24-420.png

"$convert_bin" -size 13x11 xc:'#f0f0f0' \
    -fill '#102030' -draw 'line 0,0 12,10' \
    -fill '#d06010' -draw 'rectangle 8,1 12,5' \
    -quality 75 -sampling-factor 2x1 "$target/odd-13x11-422.jpg"
reference odd-13x11-422.jpg odd-13x11-422.png

"$convert_bin" -size 16x16 gradient:'#101010-#f0f0f0' -colorspace Gray \
    -quality 80 "$target/grey-16x16.jpg"
reference grey-16x16.jpg grey-16x16.png

"$convert_bin" -size 24x24 gradient:'#201040-#e0d0a0' \
    -quality 95 -sampling-factor 1x1 "$target/smooth-24x24-444.jpg"
reference smooth-24x24-444.jpg smooth-24x24-444.png

"$convert_bin" -size 16x16 xc:'#3050a0' \
    -fill '#3050a0' -draw 'rectangle 0,0 15,15' \
    -fill '#ffffff' -draw 'rectangle 4,4 11,11' \
    -quality 90 -sampling-factor 1x1 "$target/flat-16x16-444.jpg"
reference flat-16x16-444.jpg flat-16x16-444.png

ls -l "$target"
