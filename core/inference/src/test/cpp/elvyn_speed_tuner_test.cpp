// The engine must settle on the cores that are fastest on this phone, notice when that changes, and stay within its limits.
#include <cstdio>
#include <functional>
#include <map>
#include <string>

#include "elvyn_speed_tuner.h"

using elvyn::CoreSetup;
using elvyn::SpeedTuner;

namespace {

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

std::string text(const std::vector<CoreSetup> &setups) {
    std::string out;
    for (const CoreSetup &s : setups) out += std::to_string(s.threads) + (s.fast_cores_only ? "f " : " ");
    return out;
}

constexpr SpeedTuner::Pace kPace = {.trial = 6, .check_after = 100, .settle = true};
using Speed = std::function<double(const CoreSetup &)>; // tokens per second

// Writes `tokens` tokens one by one and returns how long it took.
double write(SpeedTuner &tuner, int tokens, const Speed &speed) {
    double total = 0;
    for (int i = 0; i < tokens; ++i) {
        const double seconds = 1.0 / speed(tuner.current());
        total += seconds;
        tuner.report(1, seconds);
    }
    return total;
}

Speed table(std::map<int, double> speeds) {
    return [speeds = std::move(speeds)](const CoreSetup &s) { return speeds.at(s.threads); };
}

} // namespace

int main() {
    check(text(elvyn::core_setups(8, 2, 6)) == "2f 4 6 ", "two fast and six small cores", text(elvyn::core_setups(8, 2, 6)));
    check(text(elvyn::core_setups(8, 2, 0)) == "2f 4 6 8 ", "no limit", text(elvyn::core_setups(8, 2, 0)));
    check(text(elvyn::core_setups(8, 4, 2)) == "2 ", "a limit below the fast cores", text(elvyn::core_setups(8, 4, 2)));
    check(text(elvyn::core_setups(8, 1, 4)) == "1f 2 4 ", "one fast core", text(elvyn::core_setups(8, 1, 4)));
    check(text(elvyn::core_setups(4, 0, 0)) == "2 4 ", "all cores alike", text(elvyn::core_setups(4, 0, 0)));
    check(text(elvyn::core_setups(1, 0, 0)) == "1 " && text(elvyn::core_setups(0, 0, 0)) == "1 ", "one core or unknown");

    const auto setups = elvyn::core_setups(8, 2, 0);
    for (const int fastest : {2, 4, 6, 8}) {
        SpeedTuner tuner(setups, kPace);
        std::map<int, double> speeds = {{2, 4}, {4, 4}, {6, 4}, {8, 4}};
        speeds[fastest] = 6;
        write(tuner, 40, table(speeds));
        check(tuner.current().threads == fastest, "finds the fastest setup: " + std::to_string(fastest));
    }
    {
        SpeedTuner tuner(setups, kPace);
        write(tuner, 40, table({{2, 5.0}, {4, 5.1}, {6, 5.15}, {8, 4.0}}));
        check(tuner.current().threads == 2, "a gain of 3 percent is not worth more cores and heat");
    }
    {
        SpeedTuner tuner(setups, kPace);
        const auto cool = table({{2, 4}, {4, 6}, {6, 7}, {8, 5}});
        const double ideal = 1024 / 7.0;
        const double taken = write(tuner, 1024, cool);
        check(taken < ideal * 1.06, "looking around costs under 6 percent of a long reply", std::to_string(taken / ideal));
        write(tuner, 700, table({{2, 4}, {4, 3}, {6, 2}, {8, 1}}));
        check(tuner.current().threads == 2, "follows a phone that slowed down", std::to_string(tuner.current().threads));
    }
    {
        SpeedTuner tuner(setups, kPace);
        const auto speeds = table({{2, 4}, {4, 5}, {6, 7}, {8, 9}});
        write(tuner, 60, speeds);
        tuner.limit_threads(2);
        bool kept = true;
        for (int i = 0; i < 300; ++i) {
            kept = kept && tuner.current().threads <= 2;
            write(tuner, 1, speeds);
        }
        check(kept, "a hot phone never gets more than two threads");
        tuner.limit_threads(0);
        check(tuner.current().threads == 8, "and gets its cores back when it has cooled down");
    }
    {
        SpeedTuner tuner(elvyn::core_setups(8, 4, 0), kPace);
        tuner.limit_threads(2);
        write(tuner, 50, table({{4, 9}, {6, 9}, {8, 9}}));
        check(tuner.current().threads == 4, "with no setup that small it takes the smallest");
    }
    {
        SpeedTuner tuner(setups, kPace, setups.size() - 1);
        check(tuner.current().threads == 8, "begins with the setup it is told");
        write(tuner, 40, table({{2, 6}, {4, 5}, {6, 4}, {8, 3}}));
        check(tuner.current().threads == 2, "and still tries the others");
    }
    {
        SpeedTuner tuner({{4, false}}, kPace);
        write(tuner, 500, table({{4, 5}}));
        tuner.report(0, 0.0);
        check(tuner.current().threads == 4, "one setup stays as it is");
    }
    std::printf("%s\n", failures ? "FAILED" : "ALL PASSED");
    return failures ? 1 : 0;
}
