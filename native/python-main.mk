# These are the upstream $(BUILDPYTHON) rules with our small entry point.
android-python: Programs/android-main.o $(LINK_PYTHON_DEPS)
	$(LINKCC) $(PY_CORE_LDFLAGS) $(LINKFORSHARED) -Wl,-Map,android-python.map -o $@ $< $(LINK_PYTHON_OBJS) $(LIBS) $(MODLIBS) $(SYSLIBS)

Programs/android-main.o: python-main.c python-config.h $(PYTHON_HEADERS)
	$(CC) -c $(PY_CORE_CFLAGS) -I. -o $@ $<
