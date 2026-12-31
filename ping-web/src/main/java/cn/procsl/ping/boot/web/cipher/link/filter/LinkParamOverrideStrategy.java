package cn.procsl.ping.boot.web.cipher.link.filter;

public interface LinkParamOverrideStrategy {

    ResolvedLinkRequest resolve(LinkResolutionContext context);
}
