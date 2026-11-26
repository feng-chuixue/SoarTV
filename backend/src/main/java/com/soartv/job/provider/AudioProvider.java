package com.soartv.job.provider;

public interface AudioProvider {

    String protocol();

    MediaResult synthesize(ProviderRequest request);
}
