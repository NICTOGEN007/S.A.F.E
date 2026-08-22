from plugins.voiceassistant import run

def handle_command(text: str) -> None:
    print(f"Got: {text}")
    if "hello" in text.lower():
        print("AS")

run(on_command=handle_command)