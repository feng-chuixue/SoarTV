package com.soartv.setting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.setting.entity.AppSetting;
import com.soartv.setting.mapper.AppSettingMapper;
import org.springframework.stereotype.Service;

import java.util.Map;

/** 用户级设置的读写：一段 JSON 存在 app_setting，scope 决定是哪一块设置。 */
@Service
public class SettingService {

    private static final int PAYLOAD_LIMIT = 40000;

    private final AppSettingMapper mapper;
    private final ObjectMapper objectMapper;

    public SettingService(AppSettingMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    public Object read(Long userId, String scope) {
        AppSetting row = find(userId, scope);
        if (row == null || row.getPayload() == null || row.getPayload().isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(row.getPayload(), Object.class);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    public Object save(Long userId, String scope, Object payload) {
        if (scope == null || scope.isBlank() || scope.length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "设置项名称不合法");
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "设置内容无法序列化");
        }
        if (json.length() > PAYLOAD_LIMIT) {
            throw new BizException(ErrorCode.BAD_REQUEST, "设置内容过长");
        }
        AppSetting row = find(userId, scope);
        if (row == null) {
            row = new AppSetting();
            row.setUserId(userId);
            row.setScope(scope);
            row.setPayload(json);
            mapper.insert(row);
        } else {
            row.setPayload(json);
            mapper.updateById(row);
        }
        return read(userId, scope);
    }

    private AppSetting find(Long userId, String scope) {
        return mapper.selectOne(new LambdaQueryWrapper<AppSetting>()
                .eq(AppSetting::getUserId, userId)
                .eq(AppSetting::getScope, scope)
                .last("limit 1"));
    }
}
