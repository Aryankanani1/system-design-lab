package com.lab.l7;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public record  HttpRequest(
        String method,
        String version,
        String target,
        HttpHeaders headers,
        byte[] body) {

public String path(){
    int q = target.indexOf('?');
    if(q < 0){
        return target;
    }else {
        return target.substring(0, q);
    }
}
    public String header(String name) {
        return headers.get(name);
    }
  // should connection open after this request
    public boolean keepAlive(){
    if(headers.hasToken("Connection", "close")){
        return false;
    }
    if("HTTP/1.0".equals(version)){
        return headers.hasToken("Connection","keep-alive");
    }
    return true;
    }


    public void writeTo(OutputStream out) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append(method)
                    .append(' ')
                    .append(target)
                    .append(' ').
                    append(version).
                    append(' ').
                    append(version).
                    append("\r\n");
            headers.appendTo(sb);
            sb.append("\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
    }
}
