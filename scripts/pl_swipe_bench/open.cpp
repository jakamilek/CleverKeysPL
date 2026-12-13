#include "swipekb/swipe_net.hpp"
#include "swipekb/swipe_beam.hpp"
#include <iostream>
#include <chrono>
#include <sstream>

int main(int argc, char **argv) {
    using namespace swipekb;
    SwipeLayout layout;
    SwipeNet net;
    SwipeLexicon lex;
    if (argc != 4 || !net.load(argv[1]) || !layout.loadTsv(argv[2]) ||
        lex.loadTsv(argv[3], layout) != 205550) return 1;
    lex.finish();
    std::cerr << "OpenSwipe entries " << lex.wordCount() << "\n";
    SwipeBeamSearch beam(lex);
    std::string line;
    while (std::getline(std::cin, line)) {
        std::istringstream row(line);
        int id;
        if (!(row >> id)) return 2;
        std::vector<SwipePoint> trace;
        SwipePoint p;
        while (row >> p.x >> p.y >> p.t) {
            p.x /= 1000.f;
            p.y /= 400.f;
            trace.push_back(p);
        }
        auto start = std::chrono::steady_clock::now();
        SwipeInput input;
        std::vector<float> probs;
        if (!net.buildInput(trace, layout, 0.4f, input) || !net.forward(input, probs)) return 3;
        auto out = beam.decode(probs.data(), net.steps(), layout.size(), {}, 3);
        auto ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start).count();
        std::cout << id << "\t" << ns << "\t";
        for (auto c : out) std::cout << lex.text(c.word) << " ";
        std::cout << "\n";
    }
}
