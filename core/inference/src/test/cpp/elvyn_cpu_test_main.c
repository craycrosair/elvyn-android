int Java_cpu_test(const char *library);

int main(int argc, char **argv) { return argc == 2 ? Java_cpu_test(argv[1]) : 2; }
