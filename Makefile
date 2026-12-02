# Same source as packaging/flatpak/build.py, so the bundle name always matches what it built.
VERSION := $(shell sed -n 's/^version=//p' gradle.properties)

all:
	echo "No default" $(VERSION)

flathubLint:
	flatpak run --command=flatpak-builder-lint org.flatpak.Builder manifest packaging/flathub/net.vivenotes.ViveNotes.yml

clean:
	rm -r desktopApp/build/flatpak

buildFlatpak:
	python3 -B packaging/flatpak/build.py

flatpakInstall:
	flatpak install --user desktopApp/build/flatpak/ViveNotes-$(VERSION)-x86_64.flatpak
	flatpak run net.vivenotes.ViveNotes
