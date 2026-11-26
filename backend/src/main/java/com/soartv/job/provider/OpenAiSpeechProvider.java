package com.soartv.job.provider;

import com.soartv.common.BizException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI 兼容语音合成：POST /audio/speech 直接返回音频字节。
 */
@Component
public class OpenAiSpeechProvider implements AudioProvider {

    private final ProviderHttp http;

    public OpenAiSpeechProvider(ProviderHttp http) {
        this.http = http;
    }

    @Override
    public String protocol() {
        return "OPENAI";
    }

    @Override
    public MediaResult synthesize(ProviderRequest request) {
        if (request.prompt() == null || request.prompt().isBlank()) {
            throw BizException.badRequest("请填写要合成的文本");
        }
        String format = request.stringParam("format", "mp3");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.modelKey());
        body.put("input", request.prompt());
        body.put("voice", request.stringParam("voice", "alloy"));
        body.put("response_format", format);
        body.put("speed", request.intParam("speed", 100) / 100.0);

        request.report(30);
        byte[] audio = http.postForBytes(request.channel(), request.apiKey(), "/audio/speech", body);
        if (audio == null || audio.length == 0) {
            throw BizException.badRequest("语音渠道没有返回音频内容");
        }
        request.report(90);
        String mime = switch (format) {
            case "wav" -> "audio/wav";
            case "aac" -> "audio/aac";
            case "opus", "flac" -> "audio/mpeg";
            default -> "audio/mpeg";
        };
        return MediaResult.inline(audio, mime, "wav".equals(format) ? "wav" : "mp3");
    }
}
