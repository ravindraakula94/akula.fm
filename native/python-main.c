/* Keep the upstream command-line interface, but carry the architecture's own
 * frozen sysconfig metadata so every ABI uses the very same standard library. */
#include <Python.h>
#include "python-config.h"

static const struct _frozen modules[] = {
    {CONFIG_NAME, CONFIG_CODE, sizeof(CONFIG_CODE), 0},
    {NULL, NULL, 0, 0}
};

int main(int argc, char **argv)
{
    PyImport_FrozenModules = modules;
    return Py_BytesMain(argc, argv);
}
