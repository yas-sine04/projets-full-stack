package fr.pouls.store;

/** Un morceau de série, où qu'il soit. */
interface Source {
  long min();
  long max();
  void read(long from, long to, Samples into);
}
