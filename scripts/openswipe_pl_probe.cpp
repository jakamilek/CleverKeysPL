// Offline smoke test of the original OpenSwipe encoder and beam search.
#include "swipekb/swipe_net.hpp"
#include "swipekb/swipe_beam.hpp"
#include <iostream>
#include <cmath>

int main(int argc, char **argv) {
    using namespace swipekb;
    SwipeLayout layout;
    SwipeNet net;
    SwipeLexicon lex;
    if (argc != 4 || !net.load(argv[1]) || !layout.loadTsv(argv[2]) ||
        lex.loadTsv(argv[3], layout) != 1087) return 1;
    lex.finish();
    if (lex.wordCount() != 1087) return 7;
    SwipeBeamSearch beam(lex);
    int total = 0, first = 0, three = 0, empty = 0;
    std::string word, keys;
    float aspect;
    int count;
    while (std::cin >> word >> keys >> aspect >> count) {
        std::string actual;
        for (auto k : layout.wordKeys(word)) actual += char(layout.keys()[k].label);
        if (actual != keys || count < 2 || count > 10000) return 2;
        std::vector<SwipePoint> trace(count);
        for (auto &p : trace) if (!(std::cin >> p.x >> p.y >> p.t)) return 3;
        SwipeInput input;
        std::vector<float> probs;
        if (!net.buildInput(trace, layout, aspect, input) || !net.forward(input, probs)) return 4;
        for (auto v : probs) if (!std::isfinite(v)) return 5;
        auto out = beam.decode(probs.data(), net.steps(), layout.size(), {}, 3);
        ++total;
        empty += out.empty();
        first += !out.empty() && lex.text(out.front().word) == word;
        bool found = false;
        for (auto c : out) if (lex.text(c.word) == word) found = true;
        if (found) ++three;
        else std::cout << word << " -> " << (out.empty() ? "(empty)" : lex.text(out.front().word)) << "\n";
    }
    std::cout << "synthetic=" << total << " top1=" << first << " top3=" << three
              << " empty=" << empty << std::endl;
    return total == 1087 && three > 0 ? 0 : 6;
}
