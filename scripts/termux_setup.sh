pkg update -y
pkg install -y python termux-api
python -m venv .venv
. .venv/bin/activate
pip install --upgrade pip
pip install httpx pyyaml beautifulsoup4

mkdir -p ~/.termux/boot
cat <<'EOF' > ~/.termux/boot/portal-keeper.sh
termux-wake-lock
cd ~/portal-keeper || exit 1
. .venv/bin/activate
nohup python main.py --platform termux --webhook --webhook-port 8765 > logs/termux_boot.log 2>&1 &
EOF
chmod +x ~/.termux/boot/portal-keeper.sh
echo "Termux setup complete. Start manually with: .venv/bin/python main.py --platform termux --webhook --webhook-port 8765"
