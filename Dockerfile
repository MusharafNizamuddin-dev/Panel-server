FROM python:3.11-slim

# Install Java and wget
RUN apt-get update && apt-get install -y default-jre wget && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Copy files
COPY . .

# Install Python requirements
RUN pip install --no-cache-dir -r requirements.txt

# Download apktool
RUN mkdir -p /app/.tools && \
    wget -q https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar -O /app/.tools/apktool.jar

# Start server
CMD ["python", "app.py"]
