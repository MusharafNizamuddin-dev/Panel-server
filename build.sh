#!/bin/bash
pip install -r requirements.txt

mkdir -p /opt/render/project/.tools
cd /opt/render/project/.tools

# 1. Download Java
if [ ! -d "jdk-17" ]; then
  wget -q https://download.java.net/java/GA/jdk17.0.2/dfd4a8d0985749f896bed50d7138ee7f/8/GPL/openjdk-17.0.2_linux-x64_bin.tar.gz -O jdk.tar.gz
  tar -xzf jdk.tar.gz
  mv jdk-17* jdk-17
  rm jdk.tar.gz
fi

# 2. Download Android Build Tools (for zipalign and apksigner)
if [ ! -d "android-14" ]; then
  wget -q https://dl.google.com/android/repository/build-tools_r34-linux.zip -O build-tools.zip
  unzip -q build-tools.zip
  rm build-tools.zip
  mv android-* android-14
fi
