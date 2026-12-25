// CPython's regular CLI entry point, with stdio inherited from the PTY or pipes.
extern int Py_BytesMain(int argc, char **argv);
int main(int argc, char **argv) { return Py_BytesMain(argc, argv); }
