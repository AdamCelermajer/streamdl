# The app icon

A cat before a glowing play screen. `final-wide.webp` is the picture; Android shows its middle two thirds.
Made with Blender 5.2 (no pictures or models of others in it).

    blender -b -P watch.py -- x 3456 160 "$PWD/raw.png" 1300000 1.5   # the scene, about 15 minutes on 16 cores
    blender -b -P bloom.py -- raw.png final-wide.png 3456             # a soft glow; then saved as WebP, quality 95
    python3 appicons.py /tmp                                          # writes the files for Android, iPhone and desktop (needs Pillow)

`android/app/src/main/assets/pictures` has two cuts of the same picture for the app itself (welcome page, home page).
