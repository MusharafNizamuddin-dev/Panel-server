#!/bin/bash
pip install -r requirements.txt
mkdir -p /opt/render/project/.tools
wget -q https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar -O /opt/render/project/.tools/apktool.jar
cat > /opt/render/project/.tools/apktool << 'EOF'
#!/bin/bash
exec java -jar /opt/render/project/.tools/apktool.jar "$@"
EOF
chmod +x /opt/render/project/.tools/apktool
export PATH="/opt/render/project/.tools:$PATH"
echo "apktool installed"
/opt/render/project/.tools/apktool --version
