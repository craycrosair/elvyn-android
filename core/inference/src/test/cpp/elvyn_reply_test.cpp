// AUD-007 and AUD-008: a bad byte must not swallow the rest of a reply, and Stop must reach a reply that has not started.
#include <cstdio>
#include <string>
#include <vector>

#include "elvyn_reply.h"

namespace {

int failures = 0;

void check(bool ok, const std::string &name) {
    std::printf("%s: %s\n", ok ? "PASS" : "FAIL", name.c_str());
    if (!ok) ++failures;
}

std::string run(const std::vector<std::string> &tokens) {
    elvyn::Utf8Stream stream;
    std::string out;
    for (const auto &t : tokens) out += stream.push(t);
    return out + stream.finish();
}

const std::string kBad = "\xEF\xBF\xBD";

void characters() {
    check(run({"plain", " text"}) == "plain text", "plain text passes through");
    check(run({"\xF0\x9F", "\x98", "\x80!"}) == "\xF0\x9F\x98\x80!", "an emoji split over three tokens stays whole");

    elvyn::Utf8Stream split;
    check(split.push("a\xE2\x82") == "a", "an unfinished character is held back, the text before it is not");
    check(split.push("\xAC") == "\xE2\x82\xAC", "and comes out once it is whole");

    check(run({"a\xFF", "b", "c"}) == "a" + kBad + "bc", "text after an impossible byte still arrives");
    check(run({"\x80\x80x"}) == kBad + kBad + "x", "stray continuation bytes are replaced one by one");
    check(run({"\xE2\x82", "A"}) == kBad + "A", "an abandoned character is replaced and the next letter kept");
    check(run({"\xF0\x9F\x98", "\xF0\x9F\x98\x80"}) == kBad + "\xF0\x9F\x98\x80", "a new emoji after an abandoned one is kept");
    check(run({"\xC0\xAF", "\xED\xA0\x80", "\xF4\x90\x80\x80", "ok"}).ends_with("ok"), "overlong, surrogate and too large forms recover");
    check(run({"\xED\xA0\x80"}) == kBad + kBad + kBad, "a surrogate never becomes a character");
    check(run({"end\xF0\x9F"}) == "end" + kBad, "a character cut off by the end of the reply is replaced");

    elvyn::Utf8Stream again;
    again.push("\xE2");
    again.finish();
    check(again.push("x") == "x" && again.finish().empty(), "nothing is left over after finish");
}

void stopping() {
    elvyn::StopSignal signal;
    check(!signal.stopped(), "nothing is stopped at first");
    signal.stop_through(1);
    signal.begin(1);
    check(signal.stopped(), "Stop before the reply starts still stops it");
    signal.begin(2);
    check(!signal.stopped(), "the next reply runs");
    signal.stop_through(1);
    check(!signal.stopped(), "a late Stop for the first reply leaves the second alone");
    signal.stop_through(2);
    check(signal.stopped(), "Stop ends the running reply");
    signal.stop_through(1);
    check(signal.stopped(), "an older Stop does not undo a newer one");
}

} // namespace

int main() {
    characters();
    stopping();
    std::printf("%d failure(s)\n", failures);
    return failures == 0 ? 0 : 1;
}
