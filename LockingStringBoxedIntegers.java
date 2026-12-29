/**
* To serialize updates per user, a developer writes synchronized
* (userId) (where userId is a String or boxed Integer). Suddenly
* completely unrelated requests serialize or even deadlock! Why?
*/
