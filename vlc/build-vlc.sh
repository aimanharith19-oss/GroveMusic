#!/bin/bash
# Builds VLC for Android 3.7.2 exactly as released (no source changes) into $VLC_REPO
set -e
export VLC_REPO=${VLC_REPO:-$HOME/vlc-repo}
[ -f "$VLC_REPO/org/videolan/grove/vlc-android/3.7.2/vlc-android-3.7.2.aar" ] && exit 0
rm -rf /tmp/vlc && git clone -q --depth 1 -b 3.7.2 https://github.com/videolan/vlc-android.git /tmp/vlc
cd /tmp/vlc && touch local.properties && mkdir -p libvlcjni/libvlc
gradle --no-daemon -q -I "$GITHUB_WORKSPACE/vlc/publish.init.gradle" \
  :application:tools:publishReleasePublicationToMavenRepository \
  :application:resources:publishReleasePublicationToMavenRepository \
  :application:mediadb:publishReleasePublicationToMavenRepository \
  :application:live-plot-graph:publishReleasePublicationToMavenRepository \
  :application:vlc-android:publishReleasePublicationToMavenRepository
find "$VLC_REPO" -name "*.aar" -o -name "*.pom" | sort
