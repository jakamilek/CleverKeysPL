// Evaluate one additional suggestion, without changing positions 1 and 2.
#include "geometry_probe.hpp"

constexpr int primary = 205048;
constexpr float limits[] = {0.f, .04f, .10f, .20f};
vector<string> names;

bool contains(const Candidates& top, int id) {
    for (auto hit : top) if (names[hit.second] == names[id]) return true;
    return false;
}

void simulate(int count, unsigned seed, float sigma) {
    mt19937 gen(seed);
    normal_distribution<float> noise(0, sigma);
    for (int mode = 0; mode < 2; ++mode) {
        vector<pair<int,Path>> cases;
        while ((int)cases.size() < count) {
            int id = mode ? primary + gen() % (paths.size()-primary) : gen() % primary;
            auto p = paths[id];
            if (p.size() < 4) continue;
            for (auto& t : p) { t.x += noise(gen); t.y += noise(gen); }
            cases.emplace_back(id, p);
        }
        int saved[4]={}, lost[4]={}, changes[4]={}, before=0;
        #pragma omp parallel for reduction(+:saved[:4],lost[:4],changes[:4],before) num_threads(6)
        for (int i = 0; i < count; ++i) {
            const auto& [id,p] = cases[i];
            auto original = picks(p, 0, primary);
            auto extra = picks(p, primary, paths.size());
            bool ok = contains(original, id);
            before += ok;
            if (extra.empty() || extra[0].first > .45 || contains(original, extra[0].second)) continue;
            float margin = original.empty() ? 100 : original[0].first - extra[0].first;
            for (int k = 0; k < 4; ++k) {
                if (margin <= limits[k]) continue;
                changes[k]++;
                saved[k] += !ok && names[extra[0].second] == names[id];
                lost[k] += ok && original.size() == 3 && names[original.back().second] == names[id];
            }
        }
        cout << "samples " << count << " type " << mode << " before " << before << endl;
        for (int k = 0; k < 4; ++k)
            cout << limits[k] << " offers " << changes[k] << " recovered " << saved[k]
                 << " lost " << lost[k] << endl;
    }
}

int main() {
    if (!readWords(names) || paths.size() != primary + 52973) return 1;
    simulate(10000, 540, .15f);
    simulate(20000, 54321, .25f);
}
