-- 修正按名称推断模型能力时漏标的视频模型。
-- DMC/LL2 等网关的 /v1/models 只返回模型 ID，旧规则把 seedance、MiniMax-H3、
-- auto-hd、viduq3、Super Vega 等落成了 TEXT。这里按 ID 规律修正存量数据；
-- 新同步由 ModelService.inferCapability 使用同一套规则，避免再次写错。
UPDATE model_entry e
SET e.capability = 'VIDEO'
WHERE e.capability = 'TEXT'
  AND (
      LOWER(e.model_key) LIKE '%video%'
      OR LOWER(e.model_key) LIKE '%veo%'
      OR LOWER(e.model_key) LIKE '%kling%'
      OR LOWER(e.model_key) LIKE '%sora%'
      OR LOWER(e.model_key) LIKE '%seedance%'
      OR LOWER(e.model_key) LIKE '%minimax-h3%'
      OR LOWER(e.model_key) LIKE '%vidu%'
      OR (LOWER(e.model_key) LIKE '%vega%' AND LOWER(e.model_key) NOT LIKE '%image%')
      OR LOWER(e.model_key) = 'auto-hd'
      OR LOWER(e.model_key) LIKE 'hailuo%'
      OR LOWER(e.model_key) LIKE 'happyhorse%'
      OR LOWER(e.model_key) LIKE 'pixverse%'
      OR LOWER(e.model_key) LIKE 'ltx%'
  );
