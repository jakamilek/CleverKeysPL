#include "geometry_probe.hpp"

int position(const Path& a, int id) {
    auto v = picks(a, 0, paths.size());
    for (size_t i = 0; i < v.size(); ++i) if (v[i].second == id) return i+1;
    return 4;
}

int main() {
    vector<string> names;
    if (!readWords(names)) return 1;
    if (paths.size() != 205048) return 1;
    mt19937 gen(5299);
    normal_distribution<float> noise(0,.15);
    for (int mode = 0; mode < 3; ++mode) {
        vector<pair<Path,int>> cases;
        while (cases.size() < 10000) {
            int k = gen() % paths.size();
            auto a = paths[k];
            float lo = 10, hi = 0;
            for (auto p : a) { lo = min(lo,p.x); hi = max(hi,p.x); }
            if (hi-lo < (mode == 2 ? 7.2 : 5.2)) continue;
            for (auto& p : a) {
                if (mode == 2) p.x += .85f*(unit((3-p.x)/2)-unit((p.x-7)/2));
                if (mode) { p.x += noise(gen); p.y += noise(gen); }
            }
            cases.push_back({a,k});
        }
        int one=0, three=0, old1=0, old3=0, win=0, loss=0, active=0;
        #pragma omp parallel for reduction(+:one,three,old1,old3,win,loss,active) num_threads(6)
        for (int i = 0; i < (int)cases.size(); ++i) {
            const auto& [a,id] = cases[i];
            auto b = expandPath(a);
            int p = position(a,id), r = position(b,id);
            old1 += p==1; old3 += p<=3;
            one += r==1; three += r<=3;
            win += p>3 && r<=3;
            loss += p<=3 && r>3;
            for (size_t u = 0; u < b.size(); ++u) {
                if (b[u].x != a[u].x) { ++active; break; }
            }
        }
        cout << mode << ' ' << old1 << ' ' << one << ' ' << old3 << ' ' << three
             << ' ' << win << ' ' << loss << ' ' << active << endl;
    }
}
