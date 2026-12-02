#!/bin/bash
pip install -r requirements.txt
mkdir -p /opt/render/project/.tools
wget -q https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar -O /opt/render/project/.tools/apktool.jar
wget -q https://raw.githubusercontent.com/iBotPeaches/Apktool/master/scripts/linux/apktool -O /opt/render/project/.tools/apktool
chmod +x /opt/render/project/.tools/apktool
export PATH="/opt/render/project/.tools:$PATH"
