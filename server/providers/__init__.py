"""Server-side provider registries. Add a new built-in provider by writing a
class in the matching folder and listing it here."""

from core.registry import Registry

LLM = Registry("llm", {
    "claude": "server.providers.llm.claude:ClaudeLLM",
    "openai_compatible": "server.providers.llm.openai_compatible:OpenAICompatibleLLM",
    "ollama": "server.providers.llm.openai_compatible:OllamaLLM",
    "gemini": "server.providers.llm.gemini:GeminiLLM",
    "echo": "server.providers.llm.echo:EchoLLM",
})

STT = Registry("stt", {
    "deepgram": "server.providers.stt.deepgram:DeepgramSTT",
    "openai": "server.providers.stt.openai:OpenAISTT",
    "groq": "server.providers.stt.openai:GroqSTT",
    "google_web": "server.providers.stt.google_web:GoogleWebSTT",
    "faster_whisper": "server.providers.stt.faster_whisper:FasterWhisperSTT",
    "sttd": "server.providers.stt.sttd:SttdSTT",
    "assemblyai": "server.providers.stt.assemblyai:AssemblyAISTT",
    "speechmatics": "server.providers.stt.speechmatics:SpeechmaticsSTT",
    "gladia": "server.providers.stt.gladia:GladiaSTT",
    "google_cloud": "server.providers.stt.google_cloud:GoogleCloudSTT",
    "azure": "server.providers.stt.azure:AzureSTT",
    "elevenlabs": "server.providers.stt.elevenlabs:ElevenLabsSTT",
})

TTS = Registry("tts", {
    "openai": "server.providers.tts.openai:OpenAITTS",
    "none": "server.providers.tts.none:NoTTS",
    "elevenlabs": "server.providers.tts.elevenlabs:ElevenLabsTTS",
    "google_cloud": "server.providers.tts.google_cloud:GoogleCloudTTS",
    "azure": "server.providers.tts.azure:AzureTTS",
    "piper": "server.providers.tts.piper:PiperTTS",
})

NOTIFY = Registry("notify", {
    "telegram": "server.providers.notify.telegram:TelegramNotifier",
    "console": "server.providers.notify.console:ConsoleNotifier",
    "whatsapp": "server.providers.notify.whatsapp:WhatsAppNotifier",
})

# "builtin" (the AI model searches by itself) and "none" are handled in
# server/components.py, not here.
SEARCH = Registry("search", {
    "tavily": "server.providers.search.tavily:TavilySearch",
    "brave": "server.providers.search.brave:BraveSearch",
    "searxng": "server.providers.search.searxng:SearxngSearch",
    "duckduckgo": "server.providers.search.duckduckgo:DuckDuckGoSearch",
    "serpapi": "server.providers.search.serpapi:SerpApiSearch",
    "exa": "server.providers.search.exa:ExaSearch",
})
