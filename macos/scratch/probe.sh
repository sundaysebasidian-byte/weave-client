#!/bin/bash
# Who holds the memory: pid, output prefix
sudo heap "$1" -s > "$2.heap.txt" 2>&1
sudo malloc_history "$1" -callTree -invert -chargeSystemLibraries > "$2.inverted.txt" 2>&1
sudo malloc_history "$1" -callTree > "$2.tree.txt" 2>&1
