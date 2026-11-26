package com.soartv.job.provider;

public interface VideoProvider {

    /** 渠道协议标识，与 model_channel.protocol 对应。 */
    String protocol();

    MediaResult generate(ProviderRequest request);
}
