#!/bin/bash

source settings/general

jdk_dir="work/jdk-$JDK_MAJOR$JDK_MINOR+$JDK_PATCH"

if [[ "@OS@" == mac ]]; then
  jdk_bin="$jdk_dir/Contents/Home/bin"
  app_identity=$(security find-identity -v -p codesigning | awk -F '"' '/Developer ID Application:/ {print $2; exit}')
  jpackage_args=(--name Cinecred --icon images/icon.icns --resource-dir resources/mac --mac-app-image-sign-identity "$app_identity" @settings/jpackage-mac)
elif [[ "@OS@" == linux ]]; then
  jdk_bin="$jdk_dir/bin"
  jpackage_args=(--name cinecred)
  for cmd in tar git fakeroot dpkg-deb rpmbuild rpmsign makepkg; do
    if ! command -v $cmd > /dev/null; then
      missing_cmds+=($cmd)
    fi
  done
  if [[ ! -z "$missing_cmds" ]]; then
    echo "The following required programs are not installed: ${missing_cmds[@]}"
    exit 1
  fi
else
  exit 1
fi

mkdir work/ out/

echo "Downloading and extracting Temurin..."
curl -L "https://github.com/adoptium/temurin$JDK_MAJOR-binaries/releases/download/jdk-$JDK_MAJOR$JDK_MINOR+$JDK_PATCH/OpenJDK${JDK_MAJOR}U-jdk_@ARCH_TEMURIN@_@OS@_hotspot_$JDK_MAJOR${JDK_MINOR}_$JDK_PATCH.tar.gz" | tar -xzf - -C work/

if [[ "@OS@" == linux ]]; then
  echo "Downloading appimagetool..."
  curl -LO --output-dir work/ "https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage"
  chmod +x work/appimagetool-x86_64.AppImage
fi

echo "Collecting minimized JRE..."
"$jdk_bin/jlink" @settings/jlink $jlink_args --output work/runtime/

echo "Collecting installation image..."
"$jdk_bin/jpackage" @settings/jpackage "${jpackage_args[@]}" --input app/ --runtime-image work/runtime/ --dest work/image/

if [[ "@OS@" == mac ]]; then
  echo "Notarizing installation image..."
  ditto -c -k --norsrc work/image/ work/notarize.zip
  xcrun notarytool submit work/notarize.zip --keychain-profile notarytool-password --wait
  xcrun stapler staple work/image/Cinecred.app

  echo "Assembling ZIP archive..."
  ditto -c -k --norsrc work/image/ out/cinecred-@VERSION@-@OS@-@ARCH@.zip

  echo "Assembling and signing PKG package..."
  pkgbuild --root work/image/ --component-plist resources/pkg/component.plist --identifier Cinecred --install-location /Applications work/Cinecred.pkg
  productbuild --distribution resources/pkg/distribution.dist --package-path work/ --resources images/ --sign "Developer ID Installer" --timestamp work/out.pkg

  echo "Notarizing PKG package..."
  xcrun notarytool submit work/out.pkg --keychain-profile notarytool-password --wait
  xcrun stapler staple work/out.pkg
  mv work/out.pkg out/cinecred-@VERSION@-@ARCH@.pkg
elif [[ "@OS@" == linux ]]; then
  rm work/image/cinecred/lib/cinecred.png

  echo "Assembling TAR.GZ archive..."
  mkdir -p work/targz/cinecred/
  cp -r work/image/cinecred/* resources/linux/* images/* "$_"
  tar -czf out/cinecred-@VERSION@-@OS@-@ARCH@.tar.gz -C work/targz/ cinecred/

  echo "Assembling AppImage package..."
  mkdir -p work/AppDir/usr/
  cp -r work/image/cinecred/* "$_"
  mkdir -p work/AppDir/usr/share/applications/
  cp resources/linux/cinecred.desktop "$_"
  mkdir -p work/AppDir/usr/share/metainfo/
  cp resources/linux/cinecred.metainfo.xml "$_/cinecred.appdata.xml"
  mkdir -p work/AppDir/usr/share/icons/hicolor/scalable/apps/
  cp images/cinecred.svg "$_"
  mkdir -p work/AppDir/usr/share/icons/hicolor/256x256/apps/
  cp images/cinecred.png "$_"
  ln -s usr/bin/cinecred work/AppDir/AppRun
  ln -s usr/share/applications/cinecred.desktop work/AppDir/
  ln -s usr/share/icons/hicolor/scalable/apps/cinecred.svg work/AppDir/
  ln -s usr/share/icons/hicolor/256x256/apps/cinecred.png work/AppDir/
  ln -s cinecred.svg work/AppDir/.DirIcon
  work/appimagetool-x86_64.AppImage --no-appstream work/AppDir out/cinecred-@VERSION@-@ARCH@.appimage

  echo "Collecting DEB/RPM package tree..."
  mkdir -p work/tree/opt/cinecred/
  cp -r work/image/cinecred/* "$_"
  mkdir -p work/tree/usr/share/applications/
  cp resources/linux/cinecred.desktop "$_"
  mkdir -p work/tree/usr/share/metainfo
  cp resources/linux/cinecred.metainfo.xml "$_"
  mkdir -p work/tree/usr/share/icons/hicolor/scalable/apps/
  cp images/cinecred.svg "$_"
  mkdir -p work/tree/usr/share/icons/hicolor/256x256/apps/
  cp images/cinecred.png "$_"
  mkdir -p work/tree/usr/bin/
  ln -s /opt/cinecred/bin/cinecred "$_"

  echo "Assembling DEB package..."
  cp -r work/tree/ work/deb/
  mkdir -p work/deb/DEBIAN/
  cp resources/deb/control "$_"
  echo "Installed-Size: $(du -s work/deb/opt/ | cut -f1)" >> work/deb/DEBIAN/control
  fakeroot dpkg-deb --build work/deb out/cinecred-@VERSION@-@ARCH@.deb

  echo "Assembling and signing RPM package..."
  rpmbuild --quiet -bb resources/rpm/cinecred.spec --define "%_sourcedir $(pwd)/work/tree" --define "%_topdir $(pwd)/work/rpm" --define "%_rpmdir $(pwd)/out" --define "%_rpmfilename cinecred-@VERSION@-@ARCH@.rpm"
  rpmsign --addsign out/*.rpm

  echo "Assembling AUR commit..."
  mkdir -p out/aur/
  git -C out/aur/ clone ssh://aur@aur.archlinux.org/cinecred.git
  sed "s/{{SHA_256_HASH}}/$(sha256sum out/*.tar.gz | cut -d " " -f 1)/g" resources/aur/PKGBUILD > out/aur/cinecred/PKGBUILD
  makepkg -D out/aur/cinecred/ --printsrcinfo > out/aur/cinecred/.SRCINFO
  git -C out/aur/cinecred/ add -A
  git -C out/aur/cinecred/ commit -m "Publish Cinecred @VERSION@"

  echo "Assembling Flathub commit..."
  mkdir -p out/flathub/
  git -C out/flathub/ clone git@github.com:flathub/com.cinecred.cinecred.git
  sed "s/{{SHA_256_HASH}}/$(sha256sum out/*.tar.gz | cut -d " " -f 1)/g" resources/flathub/com.cinecred.cinecred.yml > out/flathub/com.cinecred.cinecred/com.cinecred.cinecred.yml
  git -C out/flathub/com.cinecred.cinecred/ add -A
  git -C out/flathub/com.cinecred.cinecred/ commit -m "Publish Cinecred @VERSION@"
fi

echo "Cleaning up..."
rm -rf work/
