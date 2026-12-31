package cn.procsl.ping.boot.web.cipher.link.filter;

import jakarta.servlet.http.HttpServletRequest;

public interface LinkParamOverrideStrategyProvider {

    LinkParamOverrideStrategy get(HttpServletRequest request);
}
