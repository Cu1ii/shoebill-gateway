package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.SupplierResponse;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.util.List;

public interface UpstreamProtocolExtPt extends ExtensionPointI {

    HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context);

    default boolean forceUpstreamStream(boolean clientStream) {
        return clientStream;
    }

    List<SupplierResponse> parseStreamEvent(String eventName, String dataPayload, UpstreamParseState state);

    List<SupplierResponse> parseFullBody(String body, UpstreamParseState state);

    UpstreamErrorResult classifyError(int statusCode, HttpHeaders headers, String body);
}
