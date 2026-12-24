package com.lab.l7.upstream;

import java.util.List;

// How the balancer picks a backend for a new request (round robin, least connections, ...). Copied from L4.
// `backends` is never empty: ClientHandler.forward never calls pick with an empty list.
public interface Strategy {
    Backend pick(List<Backend> backends);
}
