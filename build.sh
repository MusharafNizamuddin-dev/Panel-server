#!/bin/bash
pip install -r requirements.txt
apt-get install -y default-jdk 2>/dev/null || true
mkdir -p /opt/render/project/.tools
wget -q https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar -O /opt/render/project/.tools/apktool.jar
echo "Java version:"
java -version
echo "apktool ready"
