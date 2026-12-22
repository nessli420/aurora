#include "jni_support.h"
#include <windows.h>
#include <sapi.h>
#include <cwchar>
#include <string>

namespace {

std::wstring wide(JNIEnv *env, jstring value) {
    const jchar *chars = env->GetStringChars(value, nullptr);
    std::wstring out(reinterpret_cast<const wchar_t *>(chars), static_cast<size_t>(env->GetStringLength(value)));
    env->ReleaseStringChars(value, chars);
    return out;
}

// a voice names its languages as windows language numbers in hex, like "407" or "409;9"
bool speaks(ISpObjectToken *voice, LANGID language) {
    ISpDataKey *attributes = nullptr;
    WCHAR *languages = nullptr;
    bool found = false;
    if (SUCCEEDED(voice->OpenKey(L"Attributes", &attributes)) && SUCCEEDED(attributes->GetStringValue(L"Language", &languages))) {
        for (wchar_t *next = languages; *next && !found;) {
            wchar_t *end = nullptr;
            const unsigned long id = std::wcstoul(next, &end, 16);
            found = end != next && PRIMARYLANGID(id) == PRIMARYLANGID(language);
            next = end == next ? next + 1 : end;
        }
    }
    CoTaskMemFree(languages);
    if (attributes) attributes->Release();
    return found;
}

// the voice picked in windows when it speaks the language, otherwise the first one that does
bool choose_voice(ISpVoice *voice, LANGID language) {
    if (!language) return false;
    ISpObjectToken *token = nullptr;
    bool chosen = SUCCEEDED(voice->GetVoice(&token)) && token && speaks(token, language);
    if (token) token->Release();
    ISpObjectTokenCategory *category = nullptr;
    IEnumSpObjectTokens *tokens = nullptr;
    if (!chosen &&
        SUCCEEDED(CoCreateInstance(CLSID_SpObjectTokenCategory, nullptr, CLSCTX_ALL, IID_ISpObjectTokenCategory, reinterpret_cast<void **>(&category))) &&
        SUCCEEDED(category->SetId(SPCAT_VOICES, FALSE)) &&
        SUCCEEDED(category->EnumTokens(nullptr, nullptr, &tokens))) {
        while (!chosen && tokens->Next(1, &token, nullptr) == S_OK) {
            chosen = speaks(token, language) && SUCCEEDED(voice->SetVoice(token));
            token->Release();
        }
    }
    if (tokens) tokens->Release();
    if (category) category->Release();
    return chosen;
}

}

extern "C" JNIEXPORT jboolean JNICALL Java_com_aurora_music_desktop_natives_SpeechNative_toWave(JNIEnv *env, jobject, jstring text, jstring path, jstring language) {
    const std::wstring line = wide(env, text);
    const std::wstring file = wide(env, path);
    const LANGID spoken = LANGIDFROMLCID(LocaleNameToLCID(wide(env, language).c_str(), 0));
    const HRESULT com = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    bool ok = false;
    ISpVoice *voice = nullptr;
    ISpStream *stream = nullptr;
    WAVEFORMATEX format{WAVE_FORMAT_PCM, 1, 22050, 44100, 2, 16, 0};
    if (SUCCEEDED(CoCreateInstance(CLSID_SpVoice, nullptr, CLSCTX_ALL, IID_ISpVoice, reinterpret_cast<void **>(&voice))) &&
        choose_voice(voice, spoken) &&
        SUCCEEDED(CoCreateInstance(CLSID_SpStream, nullptr, CLSCTX_ALL, IID_ISpStream, reinterpret_cast<void **>(&stream))) &&
        SUCCEEDED(stream->BindToFile(file.c_str(), SPFM_CREATE_ALWAYS, &SPDFID_WaveFormatEx, &format, 0)) &&
        SUCCEEDED(voice->SetOutput(stream, TRUE)) &&
        SUCCEEDED(voice->Speak(line.c_str(), SPF_IS_NOT_XML, nullptr))) ok = true;
    if (stream) { stream->Close(); stream->Release(); }
    if (voice) voice->Release();
    if (SUCCEEDED(com)) CoUninitialize();
    return ok ? JNI_TRUE : JNI_FALSE;
}
