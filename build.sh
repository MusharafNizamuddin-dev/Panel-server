#!/bin/bash
pip install -r requirements.txt

# Download Java 17 portable
mkdir -p /opt/render/project/.tools
cd /opt/render/project/.tools

if [ ! -d "jdk-17" ]; then
  wget -q https://download.java.net/java/GA/jdk17.0.2/dfd4a8d0985749f896bed50d7138ee7f/8/GPL/openjdk-17.0.2_linux-x64_bin.tar.gz -O jdk.tar.gz
  tar -xzf jdk.tar.gz
  mv jdk-17* jdk-17
  rm jdk.tar.gz
fi

export JAVA_HOME=/opt/render/project/.tools/jdk-17
export PATH="$JAVA_HOME/bin:/opt/render/project/.tools:$PATH"

# Download apktool
wget -q https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar -O /opt/render/project/.tools/apktool.jar

echo "Java version:"
java -version
