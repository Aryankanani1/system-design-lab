package com.lab.l7;


import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Spliterator;
import java.util.function.Consumer;

import static org.slf4j.MDC.remove;

public final class HttpHeaders implements Iterable<HttpHeaders.Header> {


    public record Header(String name,
                         String value){}

    private final List<Header> headers = new ArrayList<>();
    public void add(String name, String value) {
        headers.add(new Header(name, value));
    }


    public void set(String name, String value) {
        remove(name);
        add(name, value);
    }

    public void remove(String name){
        headers.removeIf(h -> h.name.equalsIgnoreCase(name));
    }

    public String get(String name){
        for(Header h : headers){
            if(h.name().equalsIgnoreCase(name)){
                return h.value();
            }
        }
        return null;
    }

    public List<String> getAll(String name){
        List<String> values = new ArrayList<>();
        for (Header h : headers) {
            if (h.name().equalsIgnoreCase(name)) {
                values.add(h.value());
            }
        }
        return values;
    }

    public boolean contains(String name){
        return get(name) != null;
    }

    public boolean hasToken(String name, String token) {
        for (String value : getAll(name)) {
            for (String part : value.split(",")) {
                if (part.trim().equalsIgnoreCase(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    public int size(){
        return headers.size();
    }

    public HttpHeaders copy(){
        HttpHeaders c = new HttpHeaders();
        c.headers.addAll(headers);
        return c;
    }

    @Override
    public Iterator<HttpHeaders.Header> iterator() {
        return headers.iterator();
    }


    @Override
    public void forEach(Consumer<? super HttpHeaders.Header> action) {
        for (Header h : headers) {
            sb.append(h.name()).append(": ").append(h.value()).append("\r\n");
        }
    }

    @Override
    public Spliterator<HttpHeaders.Header> spliterator() {
        return headers.toString();
    }
}

